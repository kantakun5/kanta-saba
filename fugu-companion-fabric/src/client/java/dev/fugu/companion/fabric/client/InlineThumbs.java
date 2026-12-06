package dev.fugu.companion.fabric.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.fabric.media.InlineThumbLayout;
import dev.fugu.companion.fabric.media.InlineThumbSettings;
import dev.fugu.companion.fabric.media.InlineThumbStatus;
import dev.fugu.companion.fabric.media.MediaLineRef;
import dev.fugu.companion.fabric.media.MediaOfferDecoder;
import dev.fugu.companion.fabric.media.MediaPreviewClient;
import dev.fugu.companion.fabric.media.PreviewDecode;
import dev.fugu.companion.fabric.media.PreviewMessages;
import dev.fugu.companion.fabric.media.ThumbLru;
import dev.fugu.companion.fabric.media.ThumbPixels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Small still thumbnails under image lines in chat.
 * Download and decode stay off the render thread. The texture is uploaded on a later tick.
 */
public final class InlineThumbs {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int CACHE = 32;
    private static final int MAX_AUTOS = 24;
    private static final int MAX_ATTEMPTS = 3;
    /** Chat thumbnails are small; keep the gateway response near the texture cap. */
    private static final int THUMB_FETCH_EDGE = 512;
    private static final long SWALLOW_MS = 2_000L;
    private static final float ALPHA_EPSILON = 1.0E-5f;

    private static final ExecutorService LOADER =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "fugu-media-thumb");
                        thread.setDaemon(true);
                        return thread;
                    });

    private static final ArrayDeque<Job> QUEUE = new ArrayDeque<>();
    private static final Map<String, Phase> PHASE = new HashMap<>();
    private static final Map<String, String> CHAT_TO_ASSET = new HashMap<>();
    /** Spacer rows fixed when the message was added. Drawing must not recompute them. */
    private static final Map<String, Integer> RESERVED_ROWS = new HashMap<>();
    private static final Set<String> LIVE = new HashSet<>();
    private static final Set<String> FETCHING = new HashSet<>();
    private static final ThumbLru<Thumb> CACHE_LRU = new ThumbLru<>(CACHE);
    private static final ConcurrentLinkedQueue<Decoded> PENDING = new ConcurrentLinkedQueue<>();

    private static volatile boolean enabled = true;
    private static volatile int heightLines;
    private static volatile int thumbWidthPx = InlineThumbSettings.DEFAULT_WIDTH_PX;
    private static volatile int thumbHeightPx = InlineThumbSettings.DEFAULT_HEIGHT_PX;
    private static boolean settingsLoaded;
    private static boolean expanding;
    private static boolean renderLogged;
    private static int epoch;
    private static int scaleEpoch;
    private static boolean scaleSeen;
    private static int seenGui = 1;
    private static long seenChatBits = Double.doubleToLongBits(1.0);
    private static long seenChatSpacingBits = Double.doubleToLongBits(0.0);
    private static long lastSentAt;
    private static long notBefore;
    private static long swallowUntil;
    private static Job inflight;
    private static final InlineThumbOfferDecision.Tracker OFFER_TRACKER =
            new InlineThumbOfferDecision.Tracker();

    private enum Phase {
        LOADING,
        READY,
        FAILED
    }

    private static final class Job {
        final String chatId;
        boolean openViewer;
        boolean dropped;
        int attempts;
        long sentAt;

        Job(String chatId, boolean openViewer) {
            this.chatId = chatId;
            this.openViewer = openViewer;
        }
    }

    private static final class Thumb {
        final Identifier id;
        final int width;
        final int height;

        Thumb(Identifier id, int width, int height) {
            this.id = id;
            this.width = width;
            this.height = height;
        }
    }

    private static final class Decoded {
        final int epoch;
        final int scaleEpoch;
        final String chatId;
        final String assetId;
        final NativeImage image;
        final boolean ok;

        Decoded(int epoch, int scaleEpoch, String chatId, String assetId, NativeImage image, boolean ok) {
            this.epoch = epoch;
            this.scaleEpoch = scaleEpoch;
            this.chatId = chatId;
            this.assetId = assetId;
            this.image = image;
            this.ok = ok;
        }
    }

    private InlineThumbs() {}

    public static void register() {
        ResourceLoader.get(PackType.CLIENT_RESOURCES)
                .registerReloadListener(
                        Identifier.fromNamespaceAndPath("fugu", "chat_thumbs"),
                        (ResourceManagerReloadListener)
                                manager -> forgetTextures(Minecraft.getInstance()));
    }

    public static boolean enabled() {
        return enabled;
    }

    public static boolean expanding() {
        return expanding;
    }

    public static void beginExpand() {
        expanding = true;
    }

    public static void endExpand() {
        expanding = false;
    }

    public static void ensure(Minecraft client) {
        if (settingsLoaded) {
            return;
        }
        reload(client);
    }

    public static void reload(Minecraft client) {
        settingsLoaded = true;
        enabled = true;
        thumbWidthPx = InlineThumbSettings.DEFAULT_WIDTH_PX;
        thumbHeightPx = InlineThumbSettings.DEFAULT_HEIGHT_PX;
        heightLines = 0;
        if (client == null || client.gameDirectory == null) {
            return;
        }
        Path cfg = client.gameDirectory.toPath().resolve("config").resolve("fugu-companion").resolve("media.properties");
        if (!Files.isRegularFile(cfg)) {
            LOG.info(
                    "inline thumbnails on ({}x{} GUI px, no media.properties yet)",
                    thumbWidthPx,
                    thumbHeightPx);
            return;
        }
        try {
            Properties properties = new Properties();
            try (var in = Files.newInputStream(cfg)) {
                properties.load(in);
            }
            enabled = InlineThumbSettings.enabled(properties);
            InlineThumbSettings.Sizing sizing = InlineThumbSettings.sizing(properties);
            thumbWidthPx = sizing.widthPx();
            thumbHeightPx = sizing.heightPx();
            heightLines = sizing.heightLines();

            StringBuilder extra = new StringBuilder();
            if (properties.getProperty(InlineThumbSettings.KEY) == null) {
                extra.append(System.lineSeparator())
                        .append(InlineThumbSettings.KEY)
                        .append("=true")
                        .append(System.lineSeparator());
            }
            if (properties.getProperty(InlineThumbSettings.WIDTH_PX_KEY) == null) {
                extra.append(System.lineSeparator())
                        .append("# inlineThumbWidthPx / inlineThumbHeightPx はサムネの最大枠（GUI 単位。GUI スケールを掛ける前の px）")
                        .append(System.lineSeparator())
                        .append(InlineThumbSettings.WIDTH_PX_KEY)
                        .append('=')
                        .append(InlineThumbSettings.DEFAULT_WIDTH_PX)
                        .append(System.lineSeparator());
            }
            String legacy = properties.getProperty(InlineThumbSettings.HEIGHT_KEY);
            if (properties.getProperty(InlineThumbSettings.HEIGHT_PX_KEY) == null
                    && (legacy == null || legacy.isBlank() || "4".equals(legacy.trim()))) {
                extra.append(System.lineSeparator())
                        .append(InlineThumbSettings.HEIGHT_PX_KEY)
                        .append('=')
                        .append(InlineThumbSettings.DEFAULT_HEIGHT_PX)
                        .append(System.lineSeparator());
            }
            if (extra.length() > 0) {
                Files.writeString(cfg, extra.toString(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
            }
            if (sizing.useHeightPx()) {
                LOG.info(
                        "inline thumbnails {} ({}x{} GUI px)",
                        enabled ? "on" : "off",
                        thumbWidthPx,
                        thumbHeightPx);
            } else {
                LOG.info(
                        "inline thumbnails {} ({} GUI px wide, {} lines)",
                        enabled ? "on" : "off",
                        thumbWidthPx,
                        heightLines);
            }
        } catch (Exception ex) {
            LOG.warn("inline thumb settings failed: {}", ex.getClass().getSimpleName());
        }
    }

    public static void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        ensure(client);
        followScale(client);
        uploadPending(client);
        if (!enabled) {
            dropQueuedAutos();
        }
        if (inflight != null
                && inflight.sentAt > 0L
                && System.currentTimeMillis() - inflight.sentAt >= PreviewMessages.BUDGET_MS) {
            long timeoutNow = System.currentTimeMillis();
            Job timedOut = inflight;
            inflight = null;
            if (timedOut.openViewer) {
                tell(client, InlineThumbStatus.FAILED);
            } else if (!timedOut.dropped) {
                PHASE.put(timedOut.chatId, Phase.FAILED);
                OFFER_TRACKER.onAutoTimeout(timedOut.chatId, timeoutNow);
            }
        }
        if (inflight != null || client.player == null || client.getConnection() == null) {
            return;
        }
        Job next = QUEUE.peek();
        if (next == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (next.openViewer) {
            if (now < notBefore) {
                return;
            }
        } else if (!InlineThumbLayout.maySendAuto(now, lastSentAt, notBefore)) {
            return;
        }
        QUEUE.poll();
        try {
            client.getConnection().sendCommand("media show " + next.chatId);
            next.sentAt = now;
            inflight = next;
            lastSentAt = now;
        } catch (Throwable t) {
            QUEUE.addFirst(next);
            logFail("thumb show", t);
        }
    }

    /** Plugin message. Opens the full viewer only when the player asked. */
    public static void onOffer(Minecraft client, byte[] data) {
        long now = System.currentTimeMillis();
        Job job = inflight;
        inflight = null;
        boolean hasJob = job != null;
        boolean jobOpenViewer = job != null && job.openViewer;
        boolean jobDropped = job != null && job.dropped;
        String chatId = job == null ? null : job.chatId;
        InlineThumbOfferDecision.OfferOutcome outcome =
                OFFER_TRACKER.onOffer(hasJob, jobOpenViewer, jobDropped, now);
        if (hasJob && !jobOpenViewer) {
            swallowUntil = now + SWALLOW_MS;
        }
        if (InlineThumbOfferDecision.shouldClearLoadingPhaseOnOffer(
                        hasJob, jobOpenViewer, jobDropped, outcome)
                && chatId != null
                && PHASE.get(chatId) == Phase.LOADING) {
            PHASE.remove(chatId);
        }
        if (client == null || (!outcome.scheduleThumb() && !outcome.openViewer())) {
            return;
        }
        if (outcome.scheduleThumb() && enabled && chatId != null && LIVE.contains(chatId)) {
            try {
                MediaOfferDecoder.Offer offer = MediaOfferDecoder.decode(data);
                schedule(client, chatId, offer);
            } catch (RuntimeException ex) {
                PHASE.put(chatId, Phase.FAILED);
                logFail("thumb offer", ex);
            }
        }
        if (!outcome.openViewer()) {
            return;
        }
        try {
            MediaPreviewController.onFrame(client, data);
        } catch (Throwable t) {
            logFail("thumb viewer", t);
        }
    }

    /**
     * @return true when this click is absorbed (a show is already in flight or queued)
     */
    public static boolean interceptClick(Style style, boolean insertion) {
        if (insertion || !enabled || style == null) {
            return false;
        }
        String id = MediaLineRef.commandTarget(clickCommand(style));
        if (id == null) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.getConnection() == null) {
            return false;
        }
        swallowUntil = 0L;
        if (inflight != null && id.equals(inflight.chatId)) {
            inflight.openViewer = true;
            inflight.dropped = false;
            return true;
        }
        removeQueued(id);
        if (inflight == null) {
            Job job = new Job(id, true);
            job.sentAt = System.currentTimeMillis();
            inflight = job;
            lastSentAt = job.sentAt;
            return false;
        }
        QUEUE.addFirst(new Job(id, true));
        return true;
    }

    /** True when an automatic show's status line should stay out of chat. */
    public static boolean swallowStatus(Component content) {
        if (content == null || expanding) {
            return false;
        }
        InlineThumbStatus.Kind kind = InlineThumbStatus.classify(content.getString());
        if (kind == InlineThumbStatus.Kind.NONE) {
            return false;
        }
        boolean auto = (inflight != null && !inflight.openViewer) || System.currentTimeMillis() < swallowUntil;
        if (kind == InlineThumbStatus.Kind.PROGRESS) {
            return auto;
        }
        Job job = inflight;
        if (job != null && job.openViewer) {
            inflight = null;
            return false;
        }
        if (!auto || job == null) {
            return false;
        }
        inflight = null;
        if (kind == InlineThumbStatus.Kind.RATE && job.attempts + 1 < MAX_ATTEMPTS && !job.dropped) {
            Job again = new Job(job.chatId, false);
            again.attempts = job.attempts + 1;
            QUEUE.addFirst(again);
            notBefore = System.currentTimeMillis() + 10_000L;
            PHASE.put(job.chatId, Phase.LOADING);
        } else if (!job.dropped) {
            PHASE.put(job.chatId, Phase.FAILED);
        }
        return true;
    }

    public static boolean isSpacer(Component content) {
        return content != null
                && MediaLineRef.spacesOnly(content.getString())
                && commandId(content, 0) != null;
    }

    public static String idOf(Component content) {
        if (content == null) {
            return null;
        }
        String command = commandId(content, 0);
        if (command != null) {
            return command;
        }
        return MediaLineRef.fromPlain(content.getString());
    }

    public static String commandString(Component content, String id) {
        String original = firstCommand(content, 0);
        if (original != null && id.equals(MediaLineRef.commandTarget(original))) {
            return original;
        }
        return "media show " + id;
    }

    public static List<Component> spacerLines(Font font, int innerWidth, int lineHeight, String command) {
        int target = InlineThumbLayout.maxWidth(innerWidth, thumbWidthPx);
        int spaceWidth = 4;
        if (font != null) {
            int measured = font.width(" ");
            if (measured > 0) {
                spaceWidth = measured;
            }
        }
        int count = Math.min(180, InlineThumbLayout.spaceCount(spaceWidth, target));
        String text = " ".repeat(count);
        if (font != null) {
            int limit = Math.max(1, innerWidth - 4);
            while (count > 1 && font.width(text) > limit) {
                count--;
                text = " ".repeat(count);
            }
        }
        Style style = Style.EMPTY.withClickEvent(new ClickEvent.RunCommand(command));
        int rows = reservedRows(lineHeight);
        String chatId = MediaLineRef.commandTarget(command);
        if (chatId != null) {
            RESERVED_ROWS.put(chatId, rows);
        }
        List<Component> lines = new ArrayList<>(rows);
        for (int i = 0; i < rows; i++) {
            lines.add(Component.literal(text).withStyle(style));
        }
        return lines;
    }

    public static void retain(List<GuiMessage> messages) {
        Set<String> spaced = new HashSet<>();
        if (messages != null) {
            for (GuiMessage message : messages) {
                if (message == null || message.content() == null || !isSpacer(message.content())) {
                    continue;
                }
                String id = idOf(message.content());
                if (id != null) {
                    spaced.add(id);
                }
            }
        }
        LIVE.clear();
        LIVE.addAll(spaced);
        QUEUE.removeIf(job -> !job.openViewer && !spaced.contains(job.chatId));
        if (inflight != null && !inflight.openViewer && !spaced.contains(inflight.chatId)) {
            inflight.dropped = true;
        }
        PHASE.keySet().removeIf(id -> !spaced.contains(id));
        CHAT_TO_ASSET.keySet().removeIf(id -> !spaced.contains(id));
        RESERVED_ROWS.keySet().removeIf(id -> !spaced.contains(id));
        if (enabled) {
            for (String id : spaced) {
                if (PHASE.get(id) == Phase.READY && !hasTexture(id)) {
                    PHASE.remove(id);
                }
                if (!PHASE.containsKey(id)) {
                    enqueueAuto(id);
                }
            }
        }
        Set<String> assets = new HashSet<>();
        for (String id : spaced) {
            String mapped = CHAT_TO_ASSET.get(id);
            if (mapped != null) {
                assets.add(mapped);
            }
            if (MediaLineRef.isUuid(id)) {
                assets.add(id);
            }
        }
        releaseAll(Minecraft.getInstance(), CACHE_LRU.retain(assets));
    }

    public static void paint(
            GuiGraphicsExtractor graphics,
            Font font,
            List<GuiMessage.Line> trimmed,
            int scroll,
            int linesPerPage,
            int lineHeight,
            int innerWidth,
            int guiHeight,
            double scale,
            int ticks,
            boolean fullyVisible) {
        if (graphics == null || font == null || trimmed == null || trimmed.isEmpty()) {
            return;
        }
        if (lineHeight <= 0 || linesPerPage <= 0 || scale <= 0) {
            return;
        }
        int safeScroll = Math.max(0, scroll);
        int window = Math.min(trimmed.size() - safeScroll, linesPerPage);
        if (window <= 0) {
            return;
        }
        int chatBottom = Mth.floor((guiHeight - 40) / (float) scale);
        String groupId = null;
        int top = 0;
        int bottom = 0;
        float groupAlpha = 1f;
        for (int i = window - 1; i >= 0; i--) {
            GuiMessage.Line line = trimmed.get(i + safeScroll);
            if (line == null || line.parent() == null) {
                drawGroup(graphics, font, groupId, top, bottom, groupAlpha, innerWidth);
                groupId = null;
                continue;
            }
            float lineAlpha = InlineThumbLayout.lineAlpha(ticks, line.addedTime(), fullyVisible);
            String id = spacerId(line.parent().content());
            if (id == null || lineAlpha <= ALPHA_EPSILON) {
                drawGroup(graphics, font, groupId, top, bottom, groupAlpha, innerWidth);
                groupId = null;
                continue;
            }
            int lineBottom = chatBottom - i * lineHeight;
            int lineTop = lineBottom - lineHeight;
            if (groupId != null && !groupId.equals(id)) {
                drawGroup(graphics, font, groupId, top, bottom, groupAlpha, innerWidth);
                groupId = null;
            }
            if (groupId == null) {
                groupId = id;
                top = lineTop;
                bottom = lineBottom;
                groupAlpha = lineAlpha;
            } else {
                bottom = lineBottom;
                groupAlpha = Math.min(groupAlpha, lineAlpha);
            }
        }
        drawGroup(graphics, font, groupId, top, bottom, groupAlpha, innerWidth);
    }

    public static void forgetTextures(Minecraft client) {
        releaseAll(client, CACHE_LRU.retain(Set.of()));
        if (!enabled) {
            return;
        }
        for (String id : new ArrayList<>(LIVE)) {
            if (PHASE.get(id) == Phase.FAILED || FETCHING.contains(id)) {
                continue;
            }
            if (inflight != null && id.equals(inflight.chatId)) {
                continue;
            }
            PHASE.remove(id);
            enqueueAuto(id);
        }
    }

    public static void clear(Minecraft client) {
        epoch++;
        QUEUE.clear();
        inflight = null;
        PHASE.clear();
        LIVE.clear();
        CHAT_TO_ASSET.clear();
        RESERVED_ROWS.clear();
        FETCHING.clear();
        swallowUntil = 0L;
        OFFER_TRACKER.clear();
        releaseAll(client, CACHE_LRU.retain(Set.of()));
        drainPending();
    }

    public static void rescan(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return;
        }
        retain(((ChatMessagesAccessor) (Object) chat).fugu$allMessages());
    }

    public static void logFail(String what, Throwable error) {
        LOG.warn("{} failed: {}", what, error == null ? "-" : error.getClass().getSimpleName());
    }

    private static void drawGroup(
            GuiGraphicsExtractor graphics,
            Font font,
            String chatId,
            int top,
            int bottom,
            float alpha,
            int innerWidth) {
        if (chatId == null || bottom <= top || alpha <= ALPHA_EPSILON) {
            return;
        }
        try {
            Thumb thumb = lookup(chatId);
            Phase phase = PHASE.get(chatId);
            if (thumb == null && phase == Phase.READY) {
                PHASE.remove(chatId);
                phase = null;
            }
            if (thumb != null) {
                int maxW = InlineThumbLayout.maxWidth(innerWidth, thumbWidthPx);
                int maxH = bottom - top;
                InlineThumbLayout.Box box = InlineThumbLayout.fit(thumb.width, thumb.height, maxW, maxH);
                applyFilter(thumb, box.width(), box.height());
                graphics.blit(
                        RenderPipelines.GUI_TEXTURED,
                        thumb.id,
                        0,
                        top,
                        0f,
                        0f,
                        box.width(),
                        box.height(),
                        thumb.width,
                        thumb.height,
                        thumb.width,
                        thumb.height,
                        ARGB.white(alpha));
                return;
            }
            if (phase == Phase.FAILED) {
                graphics.text(font, InlineThumbStatus.FAILED, 0, textY(top, bottom), ARGB.color(alpha, 0xFFFFCCAA));
                return;
            }
            if (phase != Phase.LOADING && enabled) {
                enqueueAuto(chatId);
            }
            if (PHASE.get(chatId) == Phase.LOADING || FETCHING.contains(chatId)) {
                graphics.text(font, InlineThumbStatus.LOADING, 0, textY(top, bottom), ARGB.color(alpha, 0xFFDDDDDD));
            }
        } catch (Throwable t) {
            if (!renderLogged) {
                renderLogged = true;
                logFail("thumb render", t);
            }
        }
    }

    private static int textY(int top, int bottom) {
        int height = InlineThumbLayout.FONT_PX;
        return top + Math.max(0, (bottom - top - height) / 2);
    }

    private static Thumb lookup(String chatId) {
        String asset = CHAT_TO_ASSET.get(chatId);
        if (asset == null && MediaLineRef.isUuid(chatId)) {
            asset = chatId;
        }
        return asset == null ? null : CACHE_LRU.get(asset);
    }

    private static boolean hasTexture(String chatId) {
        String asset = CHAT_TO_ASSET.get(chatId);
        if (asset == null && MediaLineRef.isUuid(chatId)) {
            asset = chatId;
        }
        return asset != null && CACHE_LRU.contains(asset);
    }

    private static void enqueueAuto(String id) {
        if (!enabled || id == null) {
            return;
        }
        Phase phase = PHASE.get(id);
        if (phase == Phase.FAILED || phase == Phase.READY || FETCHING.contains(id)) {
            return;
        }
        if (inflight != null && id.equals(inflight.chatId)) {
            PHASE.put(id, Phase.LOADING);
            return;
        }
        for (Job job : QUEUE) {
            if (id.equals(job.chatId)) {
                PHASE.put(id, Phase.LOADING);
                return;
            }
        }
        trimQueue();
        QUEUE.addLast(new Job(id, false));
        PHASE.put(id, Phase.LOADING);
    }

    private static void trimQueue() {
        int autos = 0;
        for (Job job : QUEUE) {
            if (!job.openViewer) {
                autos++;
            }
        }
        if (autos < MAX_AUTOS) {
            return;
        }
        Iterator<Job> iterator = QUEUE.iterator();
        while (iterator.hasNext() && autos >= MAX_AUTOS) {
            Job job = iterator.next();
            if (!job.openViewer) {
                iterator.remove();
                PHASE.remove(job.chatId);
                autos--;
            }
        }
    }

    private static void dropQueuedAutos() {
        Iterator<Job> iterator = QUEUE.iterator();
        while (iterator.hasNext()) {
            Job job = iterator.next();
            if (!job.openViewer) {
                iterator.remove();
                PHASE.remove(job.chatId);
            }
        }
    }

    private static void removeQueued(String id) {
        QUEUE.removeIf(job -> id.equals(job.chatId));
    }

    private static void schedule(Minecraft client, String chatId, MediaOfferDecoder.Offer offer) {
        if (offer == null || client == null) {
            PHASE.put(chatId, Phase.FAILED);
            return;
        }
        if (MediaPreviewClient.rejectAssetId(offer.assetId()) != null
                || MediaPreviewClient.rejectGateway(offer.gatewayUrl()) != null) {
            PHASE.put(chatId, Phase.FAILED);
            return;
        }
        String asset = offer.assetId();
        CHAT_TO_ASSET.put(chatId, asset);
        if (hasTexture(chatId)) {
            PHASE.put(chatId, Phase.READY);
            return;
        }
        if (!FETCHING.add(chatId)) {
            return;
        }
        PHASE.put(chatId, Phase.LOADING);
        int captured = epoch;
        int capturedScale = scaleEpoch;
        int maxW = Math.min(InlineThumbLayout.MAX_WIDTH, thumbWidthPx);
        int lineHeight = InlineThumbLayout.lineHeight(chatSpacing(client));
        int rows = RESERVED_ROWS.getOrDefault(chatId, reservedRows(lineHeight));
        int maxH = lineHeight * Math.max(1, rows);
        double pixels = pixelsPerUnit(client);
        List<String> ordered = MediaGatewayState.fetchOrder(offer.gatewayUrl());
        List<String> gateways = ordered.isEmpty() ? List.of(offer.gatewayUrl()) : ordered;
        final String gateway = gateways.get(0);
        LOG.info("media thumb fetch gateway={}", gateway);
        String token = offer.readToken();
        LOADER.execute(
                () -> {
                    NativeImage image = null;
                    try {
                        if (captured != epoch) {
                            PENDING.add(new Decoded(captured, capturedScale, chatId, asset, null, false));
                            return;
                        }
                        MediaPreviewClient.Fetch fetch =
                                MediaPreviewClient.fetchWithFallback(
                                        gateways,
                                        asset,
                                        token,
                                        3000,
                                        20_000,
                                        false,
                                        THUMB_FETCH_EDGE,
                                        next -> LOG.info("media thumb fetch fallback next={}", next));
                        PreviewDecode.Plan plan = PreviewDecode.from(fetch);
                        if (!plan.ok() || plan.pngs().isEmpty()) {
                            PENDING.add(new Decoded(captured, capturedScale, chatId, asset, null, false));
                            return;
                        }
                        image = NativeImage.read(plan.pngs().get(0));
                        NativeImage small = shrink(image, maxW, maxH, pixels);
                        if (small != image) {
                            image.close();
                        }
                        PENDING.add(new Decoded(captured, capturedScale, chatId, asset, small, true));
                    } catch (Throwable t) {
                        if (image != null && !image.isClosed()) {
                            image.close();
                        }
                        PENDING.add(new Decoded(captured, capturedScale, chatId, asset, null, false));
                        logFail("thumb decode", t);
                    }
                });
    }

    private static NativeImage shrink(NativeImage image, int maxW, int maxH, double pixelsPerUnit) {
        int srcW = Math.max(1, image.getWidth());
        int srcH = Math.max(1, image.getHeight());
        InlineThumbLayout.Box display = InlineThumbLayout.fit(srcW, srcH, maxW, maxH);
        InlineThumbLayout.Box box =
                InlineThumbLayout.textureSize(srcW, srcH, display.width(), display.height(), pixelsPerUnit);
        if (box.width() == srcW && box.height() == srcH) {
            return image;
        }
        int[] src = image.getPixels();
        if (src == null || (long) srcW * srcH > src.length) {
            src = new int[srcW * srcH];
            for (int y = 0; y < srcH; y++) {
                for (int x = 0; x < srcW; x++) {
                    src[y * srcW + x] = image.getPixel(x, y);
                }
            }
        }
        int[] scaled = ThumbPixels.scale(src, srcW, srcH, box.width(), box.height());
        if (scaled == null) {
            throw new IllegalStateException("scale");
        }
        NativeImage out = new NativeImage(box.width(), box.height(), false);
        try {
            for (int y = 0; y < box.height(); y++) {
                for (int x = 0; x < box.width(); x++) {
                    out.setPixel(x, y, scaled[y * box.width() + x]);
                }
            }
            return out;
        } catch (Throwable t) {
            out.close();
            throw t;
        }
    }

    private static void uploadPending(Minecraft client) {
        Decoded decoded = PENDING.poll();
        if (decoded == null) {
            return;
        }
        FETCHING.remove(decoded.chatId);
        if (decoded.epoch != epoch || decoded.scaleEpoch != scaleEpoch) {
            closeImage(decoded.image);
            if (decoded.epoch == epoch && decoded.chatId != null && LIVE.contains(decoded.chatId)) {
                PHASE.remove(decoded.chatId);
                enqueueAuto(decoded.chatId);
            }
            return;
        }
        if (!decoded.ok || decoded.image == null) {
            closeImage(decoded.image);
            if (decoded.chatId != null && LIVE.contains(decoded.chatId)) {
                PHASE.put(decoded.chatId, Phase.FAILED);
            }
            return;
        }
        if (!LIVE.contains(decoded.chatId)) {
            closeImage(decoded.image);
            return;
        }
        try {
            int width = Math.max(1, decoded.image.getWidth());
            int height = Math.max(1, decoded.image.getHeight());
            String path = "thumb/" + decoded.assetId.toLowerCase(Locale.ROOT).replace("-", "");
            Identifier id = Identifier.fromNamespaceAndPath("fugu", path);
            Thumb previous = CACHE_LRU.remove(decoded.assetId);
            releaseOne(client, previous);
            ThumbTexture texture = new ThumbTexture(decoded.image);
            try {
                client.getTextureManager().register(id, texture);
            } catch (Throwable t) {
                texture.close();
                throw t;
            }
            List<Thumb> evicted = CACHE_LRU.put(decoded.assetId, new Thumb(id, width, height));
            releaseAll(client, evicted);
            CHAT_TO_ASSET.put(decoded.chatId, decoded.assetId);
            if (LIVE.contains(decoded.chatId)) {
                PHASE.put(decoded.chatId, Phase.READY);
            }
        } catch (Throwable t) {
            closeImage(decoded.image);
            if (LIVE.contains(decoded.chatId)) {
                PHASE.put(decoded.chatId, Phase.FAILED);
            }
            logFail("thumb upload", t);
        }
    }

    private static void drainPending() {
        Decoded decoded;
        while ((decoded = PENDING.poll()) != null) {
            closeImage(decoded.image);
        }
    }

    private static void closeImage(NativeImage image) {
        if (image != null && !image.isClosed()) {
            image.close();
        }
    }

    private static void releaseAll(Minecraft client, List<Thumb> thumbs) {
        if (thumbs == null) {
            return;
        }
        for (Thumb thumb : thumbs) {
            releaseOne(client, thumb);
        }
    }

    /** Drops baked thumbs when the window GUI scale, chat scale, or chat line spacing changes. */
    private static void followScale(Minecraft client) {
        int gui;
        double chat;
        double spacing;
        try {
            if (client.getWindow() == null) {
                return;
            }
            gui = client.getWindow().getGuiScale();
            chat = chatScale(client);
            spacing = chatSpacing(client);
        } catch (Throwable t) {
            return;
        }
        int guiKey = Math.max(1, gui);
        long chatKey = Double.doubleToLongBits(chat);
        long spacingKey = Double.doubleToLongBits(spacing);
        if (!scaleSeen) {
            scaleSeen = true;
            seenGui = guiKey;
            seenChatBits = chatKey;
            seenChatSpacingBits = spacingKey;
            return;
        }
        if (seenGui == guiKey && seenChatBits == chatKey && seenChatSpacingBits == spacingKey) {
            return;
        }
        seenGui = guiKey;
        seenChatBits = chatKey;
        seenChatSpacingBits = spacingKey;
        scaleEpoch++;
        try {
            forgetTextures(client);
        } catch (Throwable t) {
            logFail("thumb scale", t);
        }
    }

    private static int reservedRows(int lineHeight) {
        if (thumbHeightPx > 0) {
            return InlineThumbLayout.rowsForHeight(thumbHeightPx, lineHeight);
        }
        return InlineThumbSettings.clampLines(heightLines);
    }

    private static void applyFilter(Thumb thumb, int displayWidth, int displayHeight) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.getTextureManager() == null) {
                return;
            }
            if (client.getTextureManager().getTexture(thumb.id) instanceof ThumbTexture texture) {
                texture.filter(
                        InlineThumbLayout.needsLinear(
                                thumb.width, thumb.height, displayWidth, displayHeight, pixelsPerUnit(client)));
            }
        } catch (Throwable ignored) {
            // The default nearest sampler still draws.
        }
    }

    private static double pixelsPerUnit(Minecraft client) {
        int gui = 1;
        try {
            if (client != null && client.getWindow() != null) {
                gui = client.getWindow().getGuiScale();
            }
        } catch (Throwable ignored) {
            gui = 1;
        }
        return InlineThumbLayout.pixelsPerUnit(gui, chatScale(client));
    }

    private static double chatScale(Minecraft client) {
        return optionDouble(client, true);
    }

    private static double chatSpacing(Minecraft client) {
        return optionDouble(client, false);
    }

    /** Chat scale defaults to 1. Line spacing defaults to 0. A missing options screen stays at that. */
    private static double optionDouble(Minecraft client, boolean scale) {
        try {
            if (client == null || client.options == null) {
                return scale ? 1.0 : 0.0;
            }
            Object value = scale ? client.options.chatScale().get() : client.options.chatLineSpacing().get();
            if (value instanceof Number number) {
                double parsed = number.doubleValue();
                if (Double.isFinite(parsed) && parsed > 0) {
                    return parsed;
                }
            }
        } catch (Throwable ignored) {
            // Options are not ready yet.
        }
        return scale ? 1.0 : 0.0;
    }

    private static void releaseOne(Minecraft client, Thumb thumb) {
        if (thumb == null || client == null) {
            return;
        }
        try {
            client.getTextureManager().release(thumb.id);
        } catch (Throwable t) {
            logFail("thumb release", t);
        }
    }

    private static String spacerId(Component content) {
        if (!isSpacer(content)) {
            return null;
        }
        return idOf(content);
    }

    private static String commandId(Component component, int depth) {
        String raw = firstCommand(component, depth);
        return raw == null ? null : MediaLineRef.commandTarget(raw);
    }

    private static String firstCommand(Component component, int depth) {
        if (component == null || depth > 8) {
            return null;
        }
        String here = clickCommand(component.getStyle());
        if (here != null) {
            return here;
        }
        List<Component> siblings = component.getSiblings();
        if (siblings == null) {
            return null;
        }
        for (Component sibling : siblings) {
            String nested = firstCommand(sibling, depth + 1);
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    private static String clickCommand(Style style) {
        if (style == null) {
            return null;
        }
        ClickEvent event = style.getClickEvent();
        if (event instanceof ClickEvent.RunCommand run) {
            return run.command();
        }
        return null;
    }

    private static void tell(Minecraft client, String message) {
        if (client.player != null && message != null && !message.isBlank()) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + message));
        }
    }
}
