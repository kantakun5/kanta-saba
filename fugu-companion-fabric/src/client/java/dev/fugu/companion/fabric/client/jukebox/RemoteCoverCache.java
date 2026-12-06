package dev.fugu.companion.fabric.client.jukebox;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated GPU thumbnail cache for B-203 search & subscription artwork previews.
 *
 * <p>SECURITY & COMPATIBILITY:
 * <ul>
 *   <li>Only fetches HTTPS:443 URLs passing {@link CatalogSearchModels#isAllowedThumbUrl(String)} (with manual redirect re-validation, &lt;= 2 hops, 2 MiB body cap).</li>
 *   <li>Decodes JPEG/PNG off-thread via {@link ImageIO} and converts to 64x64 PNG before passing to {@link NativeImage#read} (since MC 26.2 NativeImage only decodes PNG).</li>
 *   <li>Bounded 64-entry GPU LRU cleanly released on eviction, resource reload, and server disconnect.</li>
 * </ul>
 */
public final class RemoteCoverCache {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    private static final int MAX_GPU_TEXTURES = 64;
    private static final int MAX_FAILED_CACHE = 256;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 2;
    private static final int THUMB_PX = 64;
    private static final int MAX_IMAGE_DIM = 4096;
    private static final long MAX_IMAGE_PIXELS = 16_000_000L;

    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ExecutorService loader = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fugu-jb-remote-thumb");
        t.setDaemon(true);
        return t;
    });

    private final LinkedHashMap<String, Identifier> gpuTextures = new LinkedHashMap<>(32, 0.75f, true);
    private final ConcurrentHashMap<String, Integer> inFlight = new ConcurrentHashMap<>();
    private final Set<String> failedUrls = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<DecodedThumb> pendingUploads = new ConcurrentLinkedQueue<>();
    private final AtomicInteger epoch = new AtomicInteger(0);

    public void registerReloadListener() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(
                        Identifier.fromNamespaceAndPath("fugu", "jukebox_remote_thumbs"),
                        (ResourceManagerReloadListener) manager -> releaseGpuOnly(Minecraft.getInstance()));
    }

    public Identifier getOrLoad(String rawUrl) {
        if (!CatalogSearchModels.isAllowedThumbUrl(rawUrl)) {
            return null;
        }
        String url = rawUrl.trim();
        synchronized (gpuTextures) {
            Identifier existing = gpuTextures.get(url);
            if (existing != null) {
                return existing;
            }
        }
        int capturedEpoch = epoch.get();
        if (failedUrls.contains(url) || inFlight.putIfAbsent(url, capturedEpoch) != null) {
            return null;
        }
        if (loader.isShutdown()) {
            inFlight.remove(url, capturedEpoch);
            return null;
        }
        try {
            loader.execute(() -> {
                NativeImage img = null;
                try {
                    if (capturedEpoch != epoch.get()) {
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    byte[] raw = fetchThumbBytes(url);
                    if (capturedEpoch != epoch.get()) {
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    if (raw == null || raw.length == 0) {
                        markFailed(url);
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    byte[] png = decodeAndNormalizeToPng(raw);
                    if (capturedEpoch != epoch.get()) {
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    if (png == null) {
                        markFailed(url);
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    img = NativeImage.read(new ByteArrayInputStream(png));
                    if (capturedEpoch != epoch.get()) {
                        closeImage(img);
                        inFlight.remove(url, capturedEpoch);
                        return;
                    }
                    pendingUploads.add(new DecodedThumb(capturedEpoch, url, img));
                } catch (Throwable t) {
                    closeImage(img);
                    if (capturedEpoch == epoch.get()) {
                        markFailed(url);
                    }
                    inFlight.remove(url, capturedEpoch);
                    LOG.debug("remote thumb load failed err={}", t.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException rejected) {
            inFlight.remove(url, capturedEpoch);
        }
        return null;
    }

    public void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        int curEpoch = epoch.get();
        DecodedThumb item;
        int uploaded = 0;
        while (uploaded < 4 && (item = pendingUploads.poll()) != null) {
            inFlight.remove(item.url, item.epoch);
            if (item.epoch != curEpoch || item.image == null) {
                closeImage(item.image);
                continue;
            }
            try {
                String key = sha256Short(item.url);
                Identifier id = Identifier.fromNamespaceAndPath("fugu", "jb_rthumb/" + key);
                ThumbDynamicTexture tex = new ThumbDynamicTexture(item.image);
                try {
                    client.getTextureManager().register(id, tex);
                } catch (Throwable t) {
                    tex.close();
                    throw t;
                }
                synchronized (gpuTextures) {
                    Identifier prev = gpuTextures.put(item.url, id);
                    if (prev != null && !prev.equals(id)) {
                        releaseTexture(client, prev);
                    }
                    evictExcessLocked(client);
                }
                uploaded++;
            } catch (Throwable t) {
                closeImage(item.image);
                markFailed(item.url);
            }
        }
    }

    public void clear(Minecraft client) {
        epoch.incrementAndGet();
        inFlight.clear();
        failedUrls.clear();
        DecodedThumb item;
        while ((item = pendingUploads.poll()) != null) {
            closeImage(item.image);
        }
        releaseGpuOnly(client);
    }

    public void close() {
        epoch.incrementAndGet();
        inFlight.clear();
        failedUrls.clear();
        DecodedThumb item;
        while ((item = pendingUploads.poll()) != null) {
            closeImage(item.image);
        }
        loader.shutdownNow();
    }

    private byte[] fetchThumbBytes(String initialUrl) throws IOException, InterruptedException {
        String current = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!CatalogSearchModels.isAllowedThumbUrl(current)) {
                return null;
            }
            URI uri = URI.create(current);
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("User-Agent", "FuguCompanion/1.0")
                    .GET()
                    .build();
            HttpResponse<InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            int code = resp.statusCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                closeQuietly(resp.body());
                String loc = resp.headers().firstValue("location").orElse("");
                if (loc.isBlank()) {
                    return null;
                }
                try {
                    current = uri.resolve(loc.trim()).toString();
                } catch (IllegalArgumentException badLoc) {
                    return null;
                }
                continue;
            }
            try (InputStream in = resp.body()) {
                if (code != 200) {
                    return null;
                }
                return readCapped(in, MAX_BODY_BYTES);
            }
        }
        return null;
    }

    private static byte[] decodeAndNormalizeToPng(byte[] rawBytes) throws IOException {
        BufferedImage src = readBoundedImage(rawBytes);
        if (src == null || src.getWidth() <= 0 || src.getHeight() <= 0) {
            return null;
        }
        int sw = src.getWidth();
        int sh = src.getHeight();
        int crop = Math.min(sw, sh);
        int sx = (sw - crop) / 2;
        int sy = (sh - crop) / 2;

        BufferedImage dst = new BufferedImage(THUMB_PX, THUMB_PX, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = dst.createGraphics();
        try {
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2.drawImage(src, 0, 0, THUMB_PX, THUMB_PX, sx, sy, sx + crop, sy + crop, null);
        } finally {
            g2.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        if (!ImageIO.write(dst, "png", out)) {
            return null;
        }
        return out.toByteArray();
    }

    private static BufferedImage readBoundedImage(byte[] rawBytes) throws IOException {
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_IMAGE_DIM || h > MAX_IMAGE_DIM || (long) w * h > MAX_IMAGE_PIXELS) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    private static byte[] readCapped(InputStream in, int maxBytes) throws IOException {
        if (in == null) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            total += r;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, r);
        }
        return out.toByteArray();
    }

    private void markFailed(String url) {
        if (failedUrls.size() >= MAX_FAILED_CACHE) {
            failedUrls.clear();
        }
        failedUrls.add(url);
    }

    private void releaseGpuOnly(Minecraft client) {
        synchronized (gpuTextures) {
            for (Identifier id : gpuTextures.values()) {
                releaseTexture(client, id);
            }
            gpuTextures.clear();
        }
    }

    private void evictExcessLocked(Minecraft client) {
        Iterator<Map.Entry<String, Identifier>> it = gpuTextures.entrySet().iterator();
        while (gpuTextures.size() > MAX_GPU_TEXTURES && it.hasNext()) {
            Map.Entry<String, Identifier> oldest = it.next();
            it.remove();
            releaseTexture(client, oldest.getValue());
        }
    }

    private static void releaseTexture(Minecraft client, Identifier id) {
        if (client == null || id == null) return;
        try {
            client.getTextureManager().release(id);
        } catch (Throwable ignored) {
        }
    }

    private static void closeImage(NativeImage img) {
        if (img != null && !img.isClosed()) {
            img.close();
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String sha256Short(String url) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(url.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 24);
        } catch (Exception e) {
            return Integer.toHexString(url.hashCode());
        }
    }

    private record DecodedThumb(int epoch, String url, NativeImage image) {}

    private static final class ThumbDynamicTexture extends DynamicTexture {
        ThumbDynamicTexture(NativeImage image) {
            super(() -> "fugu-jukebox-remote-thumb", image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
}
