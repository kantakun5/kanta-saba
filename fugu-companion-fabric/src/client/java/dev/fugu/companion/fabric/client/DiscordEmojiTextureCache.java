package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog.Catalog;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.emoji.EmojiDiskCache;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.media.AnimPayload;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import dev.fugu.companion.fabric.media.ThumbLru;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Async HTTP fetcher, 32 MB disk cache, and bounded 256-entry GPU texture LRU for Discord server
 * emojis fetched exclusively from MediaGateway ({@code /v1/emoji/{id}}).
 */
public final class DiscordEmojiTextureCache {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int GPU_LRU_CAPACITY = 256;
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int MAX_UPLOADS_PER_TICK = 24;
    private static final int MAX_FRAMES_HARD_CAP = 32;
    private static final int MAX_FPS_HARD_CAP = 15;
    private static final int MIN_DELAY_HARD_CAP_MS = 67;
    private static final long TRANSIENT_RETRY_COOLDOWN_MS = 30_000L;

    private static final DiscordEmojiTextureCache INSTANCE = new DiscordEmojiTextureCache();

    private static final ExecutorService LOADER =
            Executors.newFixedThreadPool(
                    4,
                    runnable -> {
                        Thread t = new Thread(runnable, "fugu-emoji-loader");
                        t.setDaemon(true);
                        return t;
                    });

    public record TextureSample(
            Identifier texId, int width, int height, int frameIndex, int frameCount) {}

    private record DecodedFrame(int delayMs, NativeImage image) {}

    private record DecodedEmoji(
            int epoch,
            String key,
            String id,
            boolean animated,
            boolean ok,
            boolean transientFailure,
            List<DecodedFrame> frames) {}

    private record FrameTex(Identifier texId, int delayMs) {}

    private static final class EmojiEntry {
        final String id;
        final boolean animated;
        final int width;
        final int height;
        final List<FrameTex> frames;
        final int[] delays;
        final long createdAtMs;

        EmojiEntry(
                String id,
                boolean animated,
                int width,
                int height,
                List<FrameTex> frames,
                int[] delays,
                long createdAtMs) {
            this.id = id;
            this.animated = animated;
            this.width = width;
            this.height = height;
            this.frames = frames;
            this.delays = delays;
            this.createdAtMs = createdAtMs;
        }
    }

    private final ThumbLru<EmojiEntry> lru = new ThumbLru<>(GPU_LRU_CAPACITY);
    private final Set<String> fetching = new HashSet<>();
    private final Map<String, Long> retryAfterMs = new HashMap<>();
    private final Map<String, Boolean> waitingConfig = new HashMap<>();
    private final ConcurrentLinkedQueue<DecodedEmoji> pending = new ConcurrentLinkedQueue<>();

    private volatile EmojiDiskCache diskCache;
    private volatile int epoch;

    private DiscordEmojiTextureCache() {}

    public static DiscordEmojiTextureCache get() {
        return INSTANCE;
    }

    public static void register() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(
                        Identifier.fromNamespaceAndPath("fugu", "discord_emojis"),
                        (ResourceManagerReloadListener)
                                manager -> get().forgetTextures(Minecraft.getInstance()));
    }

    public void configureForGameDir(Path gameDir) {
        if (gameDir == null) {
            return;
        }
        this.diskCache = new EmojiDiskCache(EmojiDiskCache.defaultDir(gameDir));
    }

    public synchronized void onCatalogUpdated(Minecraft client, Catalog catalog) {
        retryAfterMs.clear();
        waitingConfig.clear();
        if (catalog == null || catalog.emojis().isEmpty()) {
            return;
        }
        // Evict stale entries no longer in catalog to keep GPU memory tight
        Set<String> keepKeys = new HashSet<>();
        for (var entry : catalog.emojis()) {
            keepKeys.add(key(entry.id(), false));
            keepKeys.add(key(entry.id(), true));
        }
        List<EmojiEntry> dropped = lru.retain(keepKeys);
        if (!dropped.isEmpty()) {
            releaseEntries(client, dropped);
            ChatEmojiRenderer.requestRefresh();
        }
    }

    public synchronized void onMediaConfigUpdated() {
        if (waitingConfig.isEmpty()) {
            return;
        }
        List<Map.Entry<String, Boolean>> retry = new ArrayList<>(waitingConfig.entrySet());
        waitingConfig.clear();
        retryAfterMs.clear();
        for (var entry : retry) {
            request(entry.getKey(), entry.getValue());
        }
    }

    public synchronized boolean isReady(String id) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return false;
        }
        EmojiEntry animEntry = lru.get(key(id, true));
        if (animEntry != null && !animEntry.frames.isEmpty()) {
            return true;
        }
        EmojiEntry stillEntry = lru.get(key(id, false));
        if (stillEntry != null && !stillEntry.frames.isEmpty()) {
            boolean entryAnimated =
                    DiscordEmojiClientState.get()
                            .catalog()
                            .byId(id)
                            .map(DiscordEmojiCatalog.Entry::animated)
                            .orElse(false);
            if (entryAnimated
                    && DiscordEmojiClientState.get().isAnimatedEffective()
                    && !FovClientSettings.reduceMotion()) {
                request(id, true);
            }
            return true;
        }
        return false;
    }

    public synchronized TextureSample currentTexture(String id, boolean entryAnimated, long nowMs) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return null;
        }
        boolean allowAnim =
                entryAnimated
                        && DiscordEmojiClientState.get().isAnimatedEffective()
                        && !FovClientSettings.reduceMotion();
        String preferredKey = key(id, allowAnim);
        String fallbackKey = key(id, !allowAnim);
        EmojiEntry entry = lru.get(preferredKey);
        if (entry == null) {
            entry = lru.get(fallbackKey);
            if (allowAnim && entry != null) {
                request(id, true);
            }
        }
        if (entry == null || entry.frames.isEmpty()) {
            return null;
        }
        int frameIdx = 0;
        if (allowAnim && entry.animated && entry.frames.size() > 1) {
            frameIdx = AnimPayload.indexAt(entry.delays, Math.max(0L, nowMs - entry.createdAtMs));
            if (frameIdx < 0 || frameIdx >= entry.frames.size()) {
                frameIdx = 0;
            }
        }
        FrameTex frame = entry.frames.get(frameIdx);
        return new TextureSample(
                frame.texId(), entry.width, entry.height, frameIdx, entry.frames.size());
    }

    public synchronized void requestFromCatalog(String id) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return;
        }
        boolean entryAnimated =
                DiscordEmojiClientState.get()
                        .catalog()
                        .byId(id)
                        .map(DiscordEmojiCatalog.Entry::animated)
                        .orElse(false);
        request(id, entryAnimated);
    }

    public synchronized void request(String id, boolean entryAnimated) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return;
        }
        boolean wantAnim =
                entryAnimated
                        && DiscordEmojiClientState.get().isAnimatedEffective()
                        && !FovClientSettings.reduceMotion();
        String key = key(id, wantAnim);
        if (lru.get(key) != null) {
            return;
        }
        if (!wantAnim && lru.get(key(id, true)) != null) {
            return;
        }
        Long retryAt = retryAfterMs.get(key);
        if (retryAt != null) {
            if (System.currentTimeMillis() < retryAt) {
                return;
            }
            retryAfterMs.remove(key);
        }
        if (fetching.contains(key)) {
            return;
        }
        String grant = MediaGatewayState.serverGrant();
        List<String> gateways = MediaGatewayState.fetchOrder(MediaGatewayState.serverGateway());
        if (gateways.isEmpty() || grant == null || grant.isBlank()) {
            waitingConfig.put(id, entryAnimated);
            return;
        }
        if (!fetching.add(key)) {
            return;
        }
        int capturedEpoch = epoch;
        Catalog catalog = DiscordEmojiClientState.get().catalog();
        int maxFps = Math.min(MAX_FPS_HARD_CAP, Math.max(1, catalog.maxFps()));
        int maxFrames = Math.min(MAX_FRAMES_HARD_CAP, Math.max(1, catalog.maxFrames()));
        EmojiDiskCache cache = this.diskCache;
        LOADER.execute(
                () -> fetchAndDecode(capturedEpoch, key, id, wantAnim, gateways, grant, maxFps, maxFrames, cache));
    }

    public synchronized void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        int processed = 0;
        boolean uploadedAny = false;
        long now = System.currentTimeMillis();
        while (processed < MAX_UPLOADS_PER_TICK) {
            DecodedEmoji decoded = pending.poll();
            if (decoded == null) {
                break;
            }
            processed++;
            fetching.remove(decoded.key());
            if (decoded.epoch() != epoch) {
                closeDecodedFrames(decoded.frames());
                continue;
            }
            if (!decoded.ok() || decoded.frames().isEmpty()) {
                closeDecodedFrames(decoded.frames());
                long until =
                        decoded.transientFailure()
                                ? now + TRANSIENT_RETRY_COOLDOWN_MS
                                : Long.MAX_VALUE;
                retryAfterMs.put(decoded.key(), until);
                continue;
            }
            try {
                uploadEntry(client, decoded);
                retryAfterMs.remove(decoded.key());
                uploadedAny = true;
            } catch (Throwable t) {
                closeDecodedFrames(decoded.frames());
                retryAfterMs.put(decoded.key(), now + TRANSIENT_RETRY_COOLDOWN_MS);
                LOG.warn("emoji texture upload failed id={}: {}", decoded.id(), t.toString());
            }
        }
        if (uploadedAny) {
            ChatEmojiRenderer.notifyTextureReady();
        }
    }

    public synchronized void forgetTextures(Minecraft client) {
        epoch++;
        fetching.clear();
        retryAfterMs.clear();
        waitingConfig.clear();
        releaseEntries(client, lru.retain(Set.of()));
        drainPending();
        ChatEmojiRenderer.requestRefresh();
    }

    public synchronized void clear(Minecraft client) {
        forgetTextures(client);
    }

    private void uploadEntry(Minecraft client, DecodedEmoji decoded) {
        List<DecodedFrame> srcFrames = decoded.frames();
        List<FrameTex> uploaded = new ArrayList<>(srcFrames.size());
        int[] delays = new int[srcFrames.size()];
        int width = 1;
        int height = 1;
        try {
            for (int i = 0; i < srcFrames.size(); i++) {
                DecodedFrame df = srcFrames.get(i);
                NativeImage img = df.image();
                if (i == 0) {
                    width = Math.max(1, img.getWidth());
                    height = Math.max(1, img.getHeight());
                }
                String path =
                        "emoji/"
                                + decoded.id()
                                + (decoded.animated() ? "_a_" : "_s_")
                                + decoded.epoch()
                                + "_"
                                + i;
                Identifier texId = Identifier.fromNamespaceAndPath("fugu", path);
                ThumbTexture tex = new ThumbTexture(img);
                tex.filter(true);
                try {
                    client.getTextureManager().register(texId, tex);
                } catch (Throwable t) {
                    tex.close();
                    throw t;
                }
                uploaded.add(new FrameTex(texId, df.delayMs()));
                delays[i] = df.delayMs();
            }
        } catch (Throwable t) {
            releaseTexIds(client, uploaded);
            throw t;
        }
        EmojiEntry previous = lru.remove(decoded.key());
        if (previous != null) {
            releaseEntry(client, previous);
        }
        EmojiEntry entry =
                new EmojiEntry(
                        decoded.id(),
                        decoded.animated(),
                        width,
                        height,
                        List.copyOf(uploaded),
                        delays,
                        System.currentTimeMillis());
        List<EmojiEntry> evicted = lru.put(decoded.key(), entry);
        if (!evicted.isEmpty()) {
            releaseEntries(client, evicted);
            ChatEmojiRenderer.requestRefresh();
        }
    }

    private void fetchAndDecode(
            int capturedEpoch,
            String key,
            String id,
            boolean wantAnim,
            List<String> gateways,
            String grant,
            int maxFps,
            int maxFrames,
            EmojiDiskCache cache) {
        List<DecodedFrame> decodedFrames = null;
        try {
            if (capturedEpoch != epoch) {
                pending.add(new DecodedEmoji(capturedEpoch, key, id, wantAnim, false, true, List.of()));
                return;
            }
            Optional<EmojiDiskCache.CachedEntry> cached =
                    cache == null ? Optional.empty() : cache.get(id, wantAnim);
            String ifNoneMatch = cached.map(EmojiDiskCache.CachedEntry::etag).orElse("");
            FetchResult result = fetchAcrossGateways(gateways, id, wantAnim, grant, ifNoneMatch);
            if (!result.ok()) {
                pending.add(
                        new DecodedEmoji(
                                capturedEpoch, key, id, wantAnim, false, result.retryable(), List.of()));
                return;
            }
            byte[] bytes;
            String contentType;
            if (result.notModified() && cached.isPresent()) {
                bytes = cached.get().data();
                contentType = cached.get().contentType();
                if (cache != null) {
                    cache.touch(id, wantAnim);
                }
            } else {
                bytes = result.body();
                contentType = result.contentType();
                if (cache != null && bytes != null && bytes.length > 0) {
                    cache.put(id, wantAnim, bytes, result.etag(), contentType);
                }
            }
            decodedFrames = decodeBytes(bytes, contentType, wantAnim, maxFps, maxFrames);
            if (decodedFrames.isEmpty()) {
                pending.add(new DecodedEmoji(capturedEpoch, key, id, wantAnim, false, false, List.of()));
                return;
            }
            pending.add(new DecodedEmoji(capturedEpoch, key, id, wantAnim, true, false, decodedFrames));
        } catch (Throwable t) {
            closeDecodedFrames(decodedFrames);
            pending.add(new DecodedEmoji(capturedEpoch, key, id, wantAnim, false, true, List.of()));
            LOG.debug("emoji fetch/decode failed id={}: {}", id, t.toString());
        }
    }

    private static FetchResult fetchAcrossGateways(
            List<String> gateways, String id, boolean wantAnim, String grant, String ifNoneMatch) {
        FetchResult last = FetchResult.fail();
        for (String gateway : gateways) {
            if (MediaPreviewClient.rejectGateway(gateway) != null) {
                continue;
            }
            FetchResult r = fetchOne(gateway, id, wantAnim, grant, ifNoneMatch);
            if (r.ok() || !r.retryable()) {
                return r;
            }
            last = r;
        }
        return last;
    }

    private static FetchResult fetchOne(
            String gatewayBase, String id, boolean wantAnim, String grant, String ifNoneMatch) {
        String base =
                gatewayBase.endsWith("/")
                        ? gatewayBase.substring(0, gatewayBase.length() - 1)
                        : gatewayBase.trim();
        URI uri = URI.create(base + "/v1/emoji/" + id + "?anim=" + (wantAnim ? "1" : "0"));
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) uri.toURL().openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("Authorization", "Bearer " + grant);
            conn.setRequestProperty(
                    "Accept",
                    wantAnim ? AnimPayload.CONTENT_TYPE + ", image/png" : "image/png");
            if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            int status = conn.getResponseCode();
            if (status == 304) {
                return FetchResult.notModifiedResult();
            }
            if (status >= 300 && status < 400) {
                return FetchResult.fail();
            }
            if (status == 429 || status >= 500) {
                return FetchResult.retryableFail();
            }
            String contentType = conn.getContentType();
            String etag = conn.getHeaderField("ETag");
            if (status != 200) {
                return FetchResult.fail();
            }
            try (InputStream in = conn.getInputStream()) {
                if (in == null) {
                    return FetchResult.retryableFail();
                }
                byte[] body = in.readNBytes(MAX_RESPONSE_BYTES + 1);
                if (body.length == 0 || body.length > MAX_RESPONSE_BYTES) {
                    return FetchResult.fail();
                }
                return FetchResult.ok(body, etag == null ? "" : etag, contentType == null ? "" : contentType);
            }
        } catch (Exception ex) {
            return FetchResult.retryableFail();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static List<DecodedFrame> decodeBytes(
            byte[] bytes, String contentType, boolean wantAnim, int maxFps, int maxFrames) throws Exception {
        if (bytes == null || bytes.length < 8) {
            return List.of();
        }
        String lowered = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        boolean isAnimMagic =
                bytes[0] == 'F' && bytes[1] == 'A' && bytes[2] == 'N' && bytes[3] == 'I';
        boolean isPngMagic = bytes[0] == (byte) 0x89 && bytes[1] == 0x50;
        if (isAnimMagic || lowered.startsWith(AnimPayload.CONTENT_TYPE)) {
            if (!isAnimMagic) {
                return List.of();
            }
            AnimPayload.Parsed parsed = AnimPayload.parse(bytes);
            if (!parsed.ok() || parsed.frames().isEmpty()) {
                return List.of();
            }
            int frameLimit = Math.min(MAX_FRAMES_HARD_CAP, Math.max(1, maxFrames));
            int minDelayMs =
                    Math.max(
                            MIN_DELAY_HARD_CAP_MS,
                            (int) Math.ceil(1000.0 / Math.min(MAX_FPS_HARD_CAP, Math.max(1, maxFps))));
            int count = wantAnim ? Math.min(frameLimit, parsed.frames().size()) : 1;
            List<DecodedFrame> out = new ArrayList<>(count);
            try {
                for (int i = 0; i < count; i++) {
                    AnimPayload.Frame f = parsed.frames().get(i);
                    NativeImage img = NativeImage.read(f.png());
                    out.add(new DecodedFrame(Math.max(minDelayMs, f.delayMs()), img));
                }
                return List.copyOf(out);
            } catch (Throwable t) {
                closeDecodedFrames(out);
                throw t;
            }
        }
        if (isPngMagic || lowered.startsWith("image/png")) {
            if (!isPngMagic) {
                return List.of();
            }
            NativeImage img = NativeImage.read(bytes);
            return List.of(new DecodedFrame(MIN_DELAY_HARD_CAP_MS, img));
        }
        return List.of();
    }

    private static String key(String id, boolean anim) {
        return id + (anim ? ":1" : ":0");
    }

    private void drainPending() {
        DecodedEmoji d;
        while ((d = pending.poll()) != null) {
            closeDecodedFrames(d.frames());
        }
    }

    private static void closeDecodedFrames(List<DecodedFrame> frames) {
        if (frames == null) {
            return;
        }
        for (DecodedFrame f : frames) {
            if (f != null && f.image() != null && !f.image().isClosed()) {
                f.image().close();
            }
        }
    }

    private static void releaseEntries(Minecraft client, List<EmojiEntry> entries) {
        if (entries == null) {
            return;
        }
        for (EmojiEntry entry : entries) {
            releaseEntry(client, entry);
        }
    }

    private static void releaseEntry(Minecraft client, EmojiEntry entry) {
        if (entry == null) {
            return;
        }
        releaseTexIds(client, entry.frames);
    }

    private static void releaseTexIds(Minecraft client, List<FrameTex> frames) {
        if (client == null || client.getTextureManager() == null || frames == null) {
            return;
        }
        for (FrameTex f : frames) {
            try {
                client.getTextureManager().release(f.texId());
            } catch (Throwable ignored) {
                // texture already released
            }
        }
    }

    private record FetchResult(
            boolean ok, boolean retryable, boolean notModified, byte[] body, String etag, String contentType) {
        static FetchResult ok(byte[] body, String etag, String contentType) {
            return new FetchResult(true, false, false, body, etag, contentType);
        }

        static FetchResult notModifiedResult() {
            return new FetchResult(true, false, true, null, "", "");
        }

        static FetchResult fail() {
            return new FetchResult(false, false, false, null, "", "");
        }

        static FetchResult retryableFail() {
            return new FetchResult(false, true, false, null, "", "");
        }
    }
}
