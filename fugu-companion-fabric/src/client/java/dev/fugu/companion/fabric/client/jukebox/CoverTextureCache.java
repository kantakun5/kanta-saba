package dev.fugu.companion.fabric.client.jukebox;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.jukebox.ClientAudioCache;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.ProgressiveRangeAudioSource;
import dev.fugu.jukebox.core.security.JukeboxToken;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated GPU texture cache for Jukebox album covers.
 * Loads PNGs off-thread from {@link ClientAudioCache} or Bearer-authenticated gateway endpoints,
 * uploads to TextureManager on the client tick, and cleanly releases textures on eviction/disconnect.
 */
public final class CoverTextureCache {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-jukebox");
    private static final int MAX_GPU_TEXTURES = 64;

    private final JukeboxClientState state;
    private final ClientAudioCache diskCache;
    private final ProgressiveRangeAudioSource httpSource;
    private final ExecutorService loader =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "fugu-jukebox-cover");
                        t.setDaemon(true);
                        return t;
                    });

    private final LinkedHashMap<String, Identifier> gpuTextures = new LinkedHashMap<>(32, 0.75f, true);
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> waitingForToken = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<DecodedCover> pendingUploads = new ConcurrentLinkedQueue<>();
    private final AtomicInteger epoch = new AtomicInteger(0);

    public CoverTextureCache(
            JukeboxClientState state, ClientAudioCache diskCache, ProgressiveRangeAudioSource httpSource) {
        this.state = state;
        this.diskCache = diskCache;
        this.httpSource = httpSource;
    }

    public void registerReloadListener() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(
                        Identifier.fromNamespaceAndPath("fugu", "jukebox_covers"),
                        (ResourceManagerReloadListener) manager -> releaseGpuOnly(Minecraft.getInstance()));
    }

    /**
     * Returns a ready GPU texture {@link Identifier} for {@code coverHash}, or {@code null} while loading.
     * Schedules disk/network load or per-self REQUEST_COVER_TOKEN automatically when absent.
     */
    public Identifier getOrLoad(String coverHash) {
        if (!JukeboxToken.isValidSha256Hex(coverHash)) {
            return null;
        }
        synchronized (gpuTextures) {
            Identifier existing = gpuTextures.get(coverHash);
            if (existing != null) {
                return existing;
            }
        }
        if (!inFlight.contains(coverHash)) {
            scheduleLoad(coverHash);
        }
        return null;
    }

    public void onCoverTokenAvailable(String coverHash) {
        if (!JukeboxToken.isValidSha256Hex(coverHash)) {
            return;
        }
        waitingForToken.remove(coverHash);
        synchronized (gpuTextures) {
            if (gpuTextures.containsKey(coverHash)) {
                return;
            }
        }
        if (!inFlight.contains(coverHash)) {
            scheduleLoad(coverHash);
        }
    }

    public void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        int curEpoch = epoch.get();
        DecodedCover item;
        int uploaded = 0;
        while (uploaded < 4 && (item = pendingUploads.poll()) != null) {
            inFlight.remove(item.hash);
            if (item.epoch != curEpoch || item.image == null) {
                closeImage(item.image);
                continue;
            }
            try {
                Identifier id = Identifier.fromNamespaceAndPath("fugu", "jb_cover/" + item.hash);
                CoverDynamicTexture texture = new CoverDynamicTexture(item.image);
                try {
                    client.getTextureManager().register(id, texture);
                } catch (Throwable t) {
                    texture.close();
                    throw t;
                }
                synchronized (gpuTextures) {
                    Identifier prev = gpuTextures.put(item.hash, id);
                    if (prev != null && !prev.equals(id)) {
                        releaseTexture(client, prev);
                    }
                    evictExcessLocked(client);
                }
                uploaded++;
            } catch (Throwable t) {
                closeImage(item.image);
                LOG.debug("jukebox cover upload failed err={}", t.getClass().getSimpleName());
            }
        }
    }

    public void clear(Minecraft client) {
        epoch.incrementAndGet();
        inFlight.clear();
        waitingForToken.clear();
        drainPending();
        releaseGpuOnly(client);
    }

    private void releaseGpuOnly(Minecraft client) {
        synchronized (gpuTextures) {
            for (Identifier id : gpuTextures.values()) {
                releaseTexture(client, id);
            }
            gpuTextures.clear();
        }
    }

    private void scheduleLoad(String coverHash) {
        // Fast path: disk cache hit requires zero network token
        boolean onDisk = diskCache.hasCover(coverHash);
        JukeboxClientState.CoverTokenEntry tokenEntry = state.coverTokenForHash(coverHash);
        if (!onDisk && tokenEntry == null) {
            waitingForToken.add(coverHash);
            state.requestCoverTokenIfNeeded(coverHash);
            return;
        }
        if (!inFlight.add(coverHash)) {
            return;
        }
        int capturedEpoch = epoch.get();
        String activeGateway = MediaGatewayState.fetchGateway(state.mediaBaseUrl());
        loader.execute(
                () -> {
                    NativeImage img = null;
                    try {
                        if (capturedEpoch != epoch.get()) {
                            pendingUploads.add(new DecodedCover(capturedEpoch, coverHash, null));
                            return;
                        }
                        Optional<byte[]> bytes = diskCache.getCoverBytes(coverHash);
                        if (bytes.isEmpty()) {
                            JukeboxClientState.CoverTokenEntry tok = state.coverTokenForHash(coverHash);
                            if (tok != null && tok.coverToken() != null && !tok.coverToken().isBlank()) {
                                String rawUrl =
                                        tok.coverUrl() != null && !tok.coverUrl().isBlank()
                                                ? tok.coverUrl()
                                                : "/v1/jukebox/cover/" + coverHash;
                                Optional<URI> uri = state.resolveMediaUri(rawUrl, activeGateway);
                                if (uri.isPresent()) {
                                    bytes = httpSource.fetchCover(coverHash, uri.get(), tok::coverToken);
                                }
                            }
                        }
                        if (bytes.isEmpty() || capturedEpoch != epoch.get()) {
                            pendingUploads.add(new DecodedCover(capturedEpoch, coverHash, null));
                            return;
                        }
                        img = NativeImage.read(new ByteArrayInputStream(bytes.get()));
                        if (capturedEpoch != epoch.get()) {
                            closeImage(img);
                            pendingUploads.add(new DecodedCover(capturedEpoch, coverHash, null));
                            return;
                        }
                        pendingUploads.add(new DecodedCover(capturedEpoch, coverHash, img));
                    } catch (Throwable t) {
                        closeImage(img);
                        pendingUploads.add(new DecodedCover(capturedEpoch, coverHash, null));
                        LOG.debug("jukebox cover load failed err={}", t.getClass().getSimpleName());
                    }
                });
    }

    private void evictExcessLocked(Minecraft client) {
        Iterator<Map.Entry<String, Identifier>> it = gpuTextures.entrySet().iterator();
        while (gpuTextures.size() > MAX_GPU_TEXTURES && it.hasNext()) {
            Map.Entry<String, Identifier> oldest = it.next();
            it.remove();
            releaseTexture(client, oldest.getValue());
        }
    }

    private void drainPending() {
        DecodedCover item;
        while ((item = pendingUploads.poll()) != null) {
            closeImage(item.image);
        }
    }

    private static void releaseTexture(Minecraft client, Identifier id) {
        if (client == null || id == null) {
            return;
        }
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

    private record DecodedCover(int epoch, String hash, NativeImage image) {}

    private static final class CoverDynamicTexture extends DynamicTexture {
        CoverDynamicTexture(NativeImage image) {
            super(() -> "fugu-jukebox-cover", image);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
}
