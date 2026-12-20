package dev.fugu.companion.fabric.client.cooking;

import dev.fugu.companion.client.cooking.CookingAction;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.cooking.CookingProtocolCodec;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Networking for {@code fugu:cooking_s2c} ({@code FGCS} v1, max 131072B) and
 * {@code fugu:cooking_c2s} ({@code FGCC} v1, max 28672B). Raw {@code byte[]} payloads,
 * mirroring {@code FishingNetworking}.
 */
public final class CookingNetworking {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final Identifier COOKING_S2C_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "cooking_s2c");
    public static final Identifier COOKING_C2S_CHANNEL =
            Identifier.fromNamespaceAndPath("fugu", "cooking_c2s");

    /** Per-key REQUEST_VISUAL cooldown for {@link #requestVisualIfMissing(String)}. */
    private static final long REQUEST_VISUAL_COOLDOWN_MS = 5_000L;

    /** Minimum interval between two batched REQUEST_VISUAL packets (debounce). */
    private static final long VISUAL_BATCH_MIN_INTERVAL_MS = 120L;

    /** Maximum visual keys per REQUEST_VISUAL packet (wire contract). */
    private static final int VISUAL_BATCH_MAX_KEYS = 16;

    private static final ConcurrentHashMap<String, Long> LAST_VISUAL_REQUEST_MS =
            new ConcurrentHashMap<>();

    /**
     * Keys queued by the render thread via {@link #requestVisualIfMissing(String)}; flushed as
     * one batched REQUEST_VISUAL per tick by {@link #tick()} instead of one packet per key.
     */
    private static final Set<String> PENDING_VISUAL_REQUESTS =
            Collections.synchronizedSet(new LinkedHashSet<>());

    private static volatile long lastVisualBatchSendMs;

    // HELLO retry state (S2CPlayChannelEvents.REGISTER equivalent: the client-side
    // ServerboundPlayChannelEvents register event in the 26.2 Fabric API).
    private static final int HELLO_MAX_RETRIES = 40;
    private static final int HELLO_RETRY_INTERVAL_TICKS = 5;
    private static final Object HELLO_LOCK = new Object();
    private static boolean helloSent;
    private static int helloRetriesRemaining;
    private static int helloTicksSinceAttempt;

    private CookingNetworking() {}

    public static void register() {
        PayloadTypeRegistry.clientboundPlay()
                .register(CookingSnapshotPayload.TYPE, CookingSnapshotPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay()
                .register(CookingActionPayload.TYPE, CookingActionPayload.STREAM_CODEC);

        ClientPlayNetworking.registerGlobalReceiver(
                CookingSnapshotPayload.TYPE,
                (payload, context) ->
                        context.client()
                                .execute(
                                        () -> {
                                            try {
                                                CookingClientState.ApplyResult res =
                                                        CookingClientState.get()
                                                                .applyPacketBytes(payload.data());
                                                CookingProtocolCodec.S2cPacket packet =
                                                        res == null ? null : res.packet();
                                                Minecraft client = context.client();
                                                if (packet
                                                        instanceof CookingProtocolCodec.SnapshotPacket
                                                                && res.accepted()) {
                                                    CookingSnapshot snap = res.activeSnapshot();
                                                    if (snap == null) {
                                                        snap =
                                                                CookingClientState.get().snapshot();
                                                    }
                                                    if (snap != null && snap.open()) {
                                                        Screen active = client.gui.screen();
                                                        if (active instanceof FuguCookingScreen screen) {
                                                            screen.onSnapshotUpdated(snap);
                                                        } else if (active == null) {
                                                            client.gui.setScreen(
                                                                    new FuguCookingScreen(null));
                                                        } else if (active
                                                                instanceof AbstractContainerScreen<?> containerScreen) {
                                                            if (client.player != null
                                                                    && client.player.containerMenu
                                                                            == containerScreen.getMenu()) {
                                                                client.player.closeContainer();
                                                                client.gui.setScreen(
                                                                        new FuguCookingScreen(null));
                                                            }
                                                        } else if (active instanceof HubMenuScreen) {
                                                            client.gui.setScreen(
                                                                    new FuguCookingScreen(null));
                                                        }
                                                    } else if (client.gui.screen()
                                                            instanceof FuguCookingScreen screen) {
                                                        screen.markClosedByServer();
                                                        client.gui.setScreen(null);
                                                    }
                                                } else if (packet
                                                        instanceof CookingProtocolCodec.VisualDataPacket vp) {
                                                    if (res.accepted()) {
                                                        CookingVisualGpuCache.get()
                                                                .onVisualUpdated(vp.visual());
                                                        LAST_VISUAL_REQUEST_MS.remove(
                                                                vp.visual().visualKey());
                                                        if (client.gui.screen()
                                                                instanceof FuguCookingScreen screen) {
                                                            screen.onVisualCacheChanged();
                                                        }
                                                    }
                                                } else if (packet
                                                        instanceof
                                                        CookingProtocolCodec.VisualDeletePacket dp) {
                                                    if (res.accepted()) {
                                                        CookingVisualGpuCache.get()
                                                                .onVisualDeleted(dp.deletion());
                                                        LAST_VISUAL_REQUEST_MS.remove(
                                                                dp.deletion().visualKey());
                                                        if (client.gui.screen()
                                                                instanceof FuguCookingScreen screen) {
                                                            screen.onVisualCacheChanged();
                                                        }
                                                    }
                                                }
                                            } catch (Exception ex) {
                                                LOG.debug("cooking_s2c decode failed", ex);
                                            }
                                        }));

        // Client-side S2CPlayChannelEvents.REGISTER equivalent (26.2 Fabric API): when the
        // server registers the cooking_c2s channel, (re)send HELLO immediately.
        ServerboundPlayChannelEvents.REGISTER.register(
                (handler, sender, client, channels) -> {
                    if (channels != null && channels.contains(COOKING_C2S_CHANNEL) && client != null) {
                        client.execute(CookingNetworking::onHelloChannelRegistered);
                    }
                });

        LOG.info("Cooking channels: {}, {}", COOKING_S2C_CHANNEL, COOKING_C2S_CHANNEL);
    }

    public static void onPlayJoin() {
        clearRequestCooldowns();
        resetHelloState();
        trySendHello();
    }

    /** Disconnect hook: clears request cooldowns/queue and resets the HELLO retry state. */
    public static void onDisconnect() {
        clearRequestCooldowns();
        resetHelloState();
    }

    /** Clears every REQUEST_VISUAL cooldown and drops queued (unsent) visual requests. */
    public static void clearRequestCooldowns() {
        LAST_VISUAL_REQUEST_MS.clear();
        PENDING_VISUAL_REQUESTS.clear();
        lastVisualBatchSendMs = 0L;
    }

    private static void resetHelloState() {
        synchronized (HELLO_LOCK) {
            helloSent = false;
            helloRetriesRemaining = HELLO_MAX_RETRIES;
            helloTicksSinceAttempt = 0;
        }
    }

    private static void onHelloChannelRegistered() {
        synchronized (HELLO_LOCK) {
            if (helloSent) {
                return;
            }
            if (helloRetriesRemaining < HELLO_MAX_RETRIES) {
                helloRetriesRemaining = HELLO_MAX_RETRIES;
            }
        }
        trySendHello();
    }

    /** Attempts one HELLO send; retries are driven by {@link #tick()} and the register hook. */
    private static boolean trySendHello() {
        synchronized (HELLO_LOCK) {
            if (helloSent || helloRetriesRemaining <= 0) {
                return helloSent;
            }
            helloRetriesRemaining--;
            helloTicksSinceAttempt = 0;
            if (sendAction(CookingAction.hello(1))) {
                helloSent = true;
                return true;
            }
            return false;
        }
    }

    /**
     * Per-client-tick housekeeping (called from {@code ClientTickEvents.END_CLIENT_TICK}):
     * retries HELLO up to {@link #HELLO_MAX_RETRIES} times every {@link
     * #HELLO_RETRY_INTERVAL_TICKS} ticks until accepted, and flushes queued REQUEST_VISUAL keys
     * as one batched packet (at most {@link #VISUAL_BATCH_MAX_KEYS} keys, at least {@link
     * #VISUAL_BATCH_MIN_INTERVAL_MS} ms apart).
     */
    public static void tick() {
        boolean shouldRetryHello = false;
        synchronized (HELLO_LOCK) {
            if (!helloSent && helloRetriesRemaining > 0) {
                helloTicksSinceAttempt++;
                if (helloTicksSinceAttempt >= HELLO_RETRY_INTERVAL_TICKS) {
                    shouldRetryHello = true;
                }
            }
        }
        if (shouldRetryHello) {
            trySendHello();
        }
        flushPendingVisualRequests();
    }

    private static void flushPendingVisualRequests() {
        if (PENDING_VISUAL_REQUESTS.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastVisualBatchSendMs < VISUAL_BATCH_MIN_INTERVAL_MS) {
            return;
        }
        List<String> batch = new ArrayList<>(VISUAL_BATCH_MAX_KEYS);
        synchronized (PENDING_VISUAL_REQUESTS) {
            var it = PENDING_VISUAL_REQUESTS.iterator();
            while (it.hasNext() && batch.size() < VISUAL_BATCH_MAX_KEYS) {
                String key = it.next();
                // Re-validate at flush time: data may have arrived (or been deleted) meanwhile.
                boolean stale;
                try {
                    CookingClientState state = CookingClientState.get();
                    stale = state.visual(key) != null || state.isDeleted(key);
                } catch (Throwable ignored) {
                    stale = false;
                }
                if (stale) {
                    it.remove();
                    continue;
                }
                Long last = LAST_VISUAL_REQUEST_MS.get(key);
                if (last != null && now - last < REQUEST_VISUAL_COOLDOWN_MS) {
                    continue;
                }
                batch.add(key);
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        if (sendAction(CookingAction.requestVisual(batch))) {
            lastVisualBatchSendMs = now;
            for (String key : batch) {
                LAST_VISUAL_REQUEST_MS.put(key, now);
                PENDING_VISUAL_REQUESTS.remove(key);
            }
        }
    }

    public static boolean canSend() {
        Minecraft client = Minecraft.getInstance();
        return client != null
                && client.getConnection() != null
                && ClientPlayNetworking.canSend(CookingActionPayload.TYPE);
    }

    public static boolean sendAction(CookingAction action) {
        if (action == null || !action.isValid()) {
            LOG.debug("Rejecting invalid cooking_c2s action: {}", action);
            return false;
        }
        if (!canSend()) {
            LOG.debug("cooking_c2s not sendable yet; dropping {}", action);
            return false;
        }
        try {
            byte[] encoded = CookingProtocolCodec.encodeActionC2S(action);
            ClientPlayNetworking.send(new CookingActionPayload(encoded));
            return true;
        } catch (Exception ex) {
            LOG.debug("cooking_c2s send failed: {}", action, ex);
            return false;
        }
    }

    public static boolean open(String tab, long generation) {
        return sendAction(CookingAction.open(tab, generation));
    }

    public static boolean close(long generation) {
        return sendAction(CookingAction.close(generation));
    }

    public static boolean notifyClose(long generation) {
        return close(generation);
    }

    public static boolean selectTab(String tab, long generation) {
        return sendAction(CookingAction.selectTab(tab, generation));
    }

    public static boolean classicFilter(String category, int page, long generation) {
        return sendAction(CookingAction.classicFilter(category, page, generation));
    }

    public static boolean claimJournal(String milestoneId, long generation) {
        return sendAction(CookingAction.claimJournal(milestoneId, generation));
    }

    public static boolean aiDexPage(int page, String selectedComboHash, long generation) {
        return sendAction(CookingAction.aiDexPage(page, selectedComboHash, generation));
    }

    public static boolean chefConsult(long generation) {
        return sendAction(CookingAction.chefConsult(generation));
    }

    public static boolean studioSelect(String comboHash, String visualKey, long generation) {
        return sendAction(CookingAction.studioSelect(comboHash, visualKey, generation));
    }

    public static boolean studioGenerateAi(
            String comboHash, String vessel, boolean reroll, long generation) {
        return sendAction(CookingAction.studioGenerateAi(comboHash, vessel, reroll, generation));
    }

    public static boolean studioSetVessel(String visualKey, String vessel, long generation) {
        return sendAction(CookingAction.studioSetVessel(visualKey, vessel, generation));
    }

    public static boolean studioApplyCustom(
            String visualKey, String comboHash, boolean applyToHeldItem, long generation) {
        return sendAction(
                CookingAction.studioApplyCustom(visualKey, comboHash, applyToHeldItem, generation));
    }

    public static boolean studioVoxelizePng(String visualKey, String vessel, long generation) {
        return sendAction(CookingAction.studioVoxelizePng(visualKey, vessel, generation));
    }

    public static boolean studioDeleteArt(String visualKey, long generation) {
        return sendAction(CookingAction.studioDeleteArt(visualKey, generation));
    }

    public static boolean shopBuy(String sku, long generation) {
        return sendAction(CookingAction.shopBuy(sku, generation));
    }

    /**
     * B-238 strict v2 utensil equipment purchase ({@code SHOP_BUY} + equipment binding). Sends
     * nothing (returns {@code false}) unless the latest snapshot passes the strict guard (root
     * {@code equipmentContractVersion == 2} plus a usable row {@code quoteId}) and the row is
     * unlocked with no reject reason. Seasonings must use {@link #shopBuy(String, long)} instead.
     */
    public static boolean shopBuyEquipment(CookingSnapshot.ShopItem item, long generation) {
        if (item == null || !item.equipment()) {
            return false;
        }
        CookingClientState state = CookingClientState.get();
        if (!state.isEquipmentPurchasable(item)) {
            LOG.debug("cooking utensil buy blocked: {}", state.equipmentRejectReason(item));
            return false;
        }
        return sendAction(
                CookingAction.buyUtensilEquipment(
                        item.sku(),
                        generation,
                        item.itemKey(),
                        item.quoteId(),
                        UUID.randomUUID().toString(),
                        item.expectedPriceMinor(),
                        item.catalogGeneration(),
                        item.viewEpoch()));
    }

    public static boolean openTraderShop(String traderId, long generation) {
        return sendAction(CookingAction.openTraderShop(traderId, generation));
    }

    public static boolean openTraderShop(long generation) {
        return openTraderShop("food", generation);
    }

    public static boolean toggleMinigame(long generation) {
        return sendAction(CookingAction.toggleMinigame(generation));
    }

    public static boolean openClassicChest(long generation) {
        return sendAction(CookingAction.openClassicChest(generation));
    }

    public static boolean requestVisual(List<String> visualKeys) {
        if (visualKeys == null || visualKeys.isEmpty() || visualKeys.size() > 16) {
            return false;
        }
        return sendAction(CookingAction.requestVisual(visualKeys));
    }

    /**
     * Queues a {@code REQUEST_VISUAL} for {@code visualKey} when the wire cache does not have it
     * yet ({@code !state.hasVisual(key)} semantics), it is not tombstoned as deleted, and the
     * 5-second per-key cooldown has elapsed. This never sends immediately: {@link #tick()}
     * flushes the queue as one batched packet (max 16 keys, &ge;120ms apart), so render paths
     * firing for many keys in one frame produce a single packet. Called from hot render paths,
     * so it stays allocation-light and never throws.
     */
    public static void requestVisualIfMissing(String visualKey) {
        if (visualKey == null || visualKey.isBlank()) {
            return;
        }
        String key = visualKey.trim();
        try {
            CookingClientState state = CookingClientState.get();
            if (state.visual(key) != null || state.isDeleted(key)) {
                return;
            }
            long now = System.currentTimeMillis();
            Long last = LAST_VISUAL_REQUEST_MS.get(key);
            if (last != null && now - last < REQUEST_VISUAL_COOLDOWN_MS) {
                return;
            }
            PENDING_VISUAL_REQUESTS.add(key);
        } catch (Throwable ignored) {
            // render-path helper: never propagate
        }
    }

    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    /**
     * Reads a local PNG (at most 65536B, PNG signature checked) and uploads it as BEGIN ->
     * 16384B chunks (at most 4) -> COMMIT. Must be called on the client thread for the send
     * itself (the file read is small and local).
     *
     * @return {@code ""} on success, otherwise a short Japanese reason
     */
    public static String uploadCustomPng(
            Path pngPath, String displayName, String vessel, boolean applyToHeldItem, String comboHash) {
        if (pngPath == null || !Files.isRegularFile(pngPath)) {
            return "PNGファイルが見つかりません";
        }
        byte[] pngBytes;
        try {
            long size = Files.size(pngPath);
            if (size > CookingProtocolCodec.MAX_PNG_TOTAL_BYTES) {
                return "PNGが大きすぎます（64KB以下にしてください）";
            }
            pngBytes = Files.readAllBytes(pngPath);
        } catch (Exception ex) {
            return "PNGを読み込めませんでした";
        }
        if (pngBytes.length == 0 || pngBytes.length > CookingProtocolCodec.MAX_PNG_TOTAL_BYTES) {
            return "PNGが大きすぎます（64KB以下にしてください）";
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (pngBytes.length <= i || pngBytes[i] != PNG_SIGNATURE[i]) {
                return "PNG形式のファイルではありません";
            }
        }
        String name =
                displayName == null || displayName.isBlank()
                        ? (pngPath.getFileName() == null ? "custom.png" : pngPath.getFileName().toString())
                        : displayName;
        boolean ok = uploadPngBytes(name, pngBytes, vessel, applyToHeldItem, comboHash);
        return ok ? "" : "アップロードに失敗しました（接続を確認してください）";
    }

    /**
     * Splits raw PNG bytes into 16384B chunks (at most 4 chunks / 65536B total).
     *
     * @throws IllegalArgumentException when {@code data} is null, empty, or over 65536B
     */
    public static List<byte[]> splitChunks(byte[] data) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("empty png data");
        }
        if (data.length > CookingProtocolCodec.MAX_PNG_TOTAL_BYTES) {
            throw new IllegalArgumentException(
                    "png data exceeds " + CookingProtocolCodec.MAX_PNG_TOTAL_BYTES + " bytes: " + data.length);
        }
        int chunkSize = CookingProtocolCodec.MAX_PNG_CHUNK_RAW_BYTES;
        List<byte[]> out = new ArrayList<>((data.length + chunkSize - 1) / chunkSize);
        for (int offset = 0; offset < data.length; offset += chunkSize) {
            int len = Math.min(chunkSize, data.length - offset);
            out.add(Arrays.copyOfRange(data, offset, offset + len));
        }
        return out;
    }

    /**
     * Truncates an upload display name to 128 chars without splitting a surrogate pair: when
     * the 128th char would be a lone high surrogate (its low half lies beyond the cut), the
     * name is cut at 127 chars instead.
     */
    static String truncateUploadName(String name) {
        if (name == null || name.length() <= 128) {
            return name == null ? "" : name;
        }
        int end = 128;
        if (Character.isHighSurrogate(name.charAt(end - 1))) {
            end = 127;
        }
        return name.substring(0, end);
    }

    /**
     * Sends BEGIN -> CHUNK x N -> COMMIT for one PNG upload. Must be called on the client
     * thread (file/clipboard preparation happens on the caller's background thread).
     *
     * @return {@code true} when every frame was handed to the network layer
     */
    public static boolean uploadPngBytes(
            String name, byte[] pngBytes, String vessel, boolean applyToHeldItem, String comboHash) {
        List<byte[]> chunks;
        try {
            chunks = splitChunks(pngBytes);
        } catch (IllegalArgumentException ex) {
            LOG.debug("cooking png upload rejected: {}", ex.getMessage());
            return false;
        }
        String uploadId = "up_" + UUID.randomUUID();
        String safeName = name == null || name.isBlank() ? "マイアート" : name.trim();
        safeName = truncateUploadName(safeName);
        if (!sendAction(
                CookingAction.uploadPngBegin(
                        uploadId, safeName, pngBytes.length, chunks.size(), vessel, applyToHeldItem, comboHash))) {
            return false;
        }
        // Chunks are sent strictly in 0-based sequential order (chunkIndex == loop index).
        for (int chunkIndex = 0; chunkIndex < chunks.size(); chunkIndex++) {
            if (!sendAction(CookingAction.uploadPngChunk(uploadId, chunkIndex, chunks.get(chunkIndex)))) {
                return false;
            }
        }
        return sendAction(CookingAction.uploadPngCommit(uploadId));
    }

    public record CookingSnapshotPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CookingSnapshotPayload> TYPE =
                new CustomPacketPayload.Type<>(COOKING_S2C_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CookingSnapshotPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CookingSnapshotPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CookingActionPayload(byte[] data) implements CustomPacketPayload {
        public static final CustomPacketPayload.Type<CookingActionPayload> TYPE =
                new CustomPacketPayload.Type<>(COOKING_C2S_CHANNEL);

        public static final StreamCodec<FriendlyByteBuf, CookingActionPayload> STREAM_CODEC =
                StreamCodec.of(
                        (buf, payload) -> buf.writeBytes(payload.data()),
                        buf -> new CookingActionPayload(readRemainder(buf)));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static byte[] readRemainder(FriendlyByteBuf buf) {
        byte[] out = new byte[buf.readableBytes()];
        buf.readBytes(out);
        return out;
    }
}
