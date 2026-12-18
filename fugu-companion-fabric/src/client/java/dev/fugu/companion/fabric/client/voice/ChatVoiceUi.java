package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;
import dev.fugu.companion.client.media.MediaGatewaySetting;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.client.voice.VoiceOggEncoder;
import dev.fugu.companion.client.voice.VoiceSessionModel;
import dev.fugu.companion.client.voice.VoiceTime;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.media.UploadMessages;
import dev.fugu.companion.fabric.media.VoiceMessages;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import dev.fugu.companion.fabric.media.VoiceUiLayout.Geometry;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chat voice-message UI (B-261): voice button next to the emoji button,
 * recording/preview panel above the input, upload via the media gateway.
 * Clicks are resolved before the emoji UI. Closing the chat screen (or
 * disconnecting / changing level) discards any recording or preview and
 * aborts an in-flight upload (connection disconnect + worker interrupt), so
 * {@code /media voice} is never sent for an aborted upload. After a
 * successful upload the preview is kept until the server's own
 * {@code [ボイス]} line (or a rejection) confirms the publish. Mic
 * open/stop and Opus encode run on a worker thread. Uses
 * {@link McGuiChrome}/{@link McUiPalette} stone styling.
 */
public final class ChatVoiceUi {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final VoiceSessionModel SESSION = new VoiceSessionModel();
    private static final VoiceRecorder RECORDER = new VoiceRecorder();
    private static final AtomicBoolean SENDING = new AtomicBoolean(false);
    private static final AtomicLong SEND_SEQ = new AtomicLong(0L);
    private static final AtomicLong SENDING_GEN = new AtomicLong(0L);
    /** Serial worker for mic open/stop and Opus encode; the render/client thread never blocks on them. */
    private static final ExecutorService WORKER =
            Executors.newSingleThreadExecutor(
                    runnable -> {
                        Thread thread = new Thread(runnable, "fugu-voice-ui-worker");
                        thread.setDaemon(true);
                        return thread;
                    });
    private static final AtomicLong ENCODE_SEQ = new AtomicLong(0L);
    private static final AtomicBoolean ENCODING = new AtomicBoolean(false);
    /** How long after {@code /media voice} we watch chat for our own line / a rejection before giving up. */
    private static final long CONFIRM_WINDOW_MS = 5_000L;

    private static byte[] previewOgg;
    private static byte[] previewWaveform;
    private static int previewDurationMs;
    private static int previewPcmCount;
    private static String lastSentAssetId;
    private static String lastSendError;

    private static volatile boolean startingRecording;
    private static volatile Thread sendThread;
    private static volatile MediaUploadClient sendClient;
    private static volatile AtomicBoolean sendCancelFlag;
    private static volatile boolean uploadInFlight;
    private static volatile boolean sendConfirmed;
    // Send-confirmation watch state (client thread only).
    private static String pendingConfirmAssetId;
    private static long pendingConfirmDeadlineMs;
    private static long pendingConfirmGeneration;
    /** Pre-send chat head message (identity anchor); history is newest-first, so newer lines sit before it. */
    private static GuiMessage pendingConfirmAnchor;
    private static boolean pendingConfirmTimedOut;
    /** After the normal window expires unconfirmed, keep watching this long for a late own line. */
    private static final long LATE_CONFIRM_WINDOW_MS = 60_000L;
    /** Generation owning the ENCODING flag (0 = none); stale encodes must not clear a newer encode's flag. */
    private static final java.util.concurrent.atomic.AtomicLong ENCODING_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** Capture generation of the last successful mic start (worker), for the discard generation guard. */
    private static final java.util.concurrent.atomic.AtomicLong CAPTURE_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);

    private ChatVoiceUi() {}

    public static void onChatInit(ChatScreen screen, EditBox chatInput) {
        // Input width already accounts for the voice button (see ChatEmojiUi).
    }

    /** Chat screen closed: discard recording/preview immediately and never upload. */
    public static void onChatRemoved() {
        VoicePlaybackService.onChatRemoved(Minecraft.getInstance());
        discardAll();
    }

    public static void onDisconnect() {
        discardAll();
    }

    public static void onLevelChange() {
        discardAll();
    }

    private static void discardAll() {
        SEND_SEQ.incrementAndGet();
        invalidateEncode();
        startingRecording = false;
        cancelInFlightSend();
        clearPendingConfirm();
        if (!uploadInFlight) {
            // No worker will post a completion, so settle the sending state now.
            // While an upload is in flight, SENDING/SENDING_GEN stay set until
            // onSendFinished runs on the client thread (abort completion).
            SENDING_GEN.set(0L);
            SENDING.set(false);
        }
        queueRecorderDiscard();
        VoicePlaybackService.stopPreview();
        SESSION.cancel();
        clearPreview();
        sendConfirmed = false;
    }

    /** Cancels the in-flight upload (if any) without touching send state: disconnect + interrupt. */
    private static void cancelInFlightSend() {
        AtomicBoolean flag = sendCancelFlag;
        if (flag != null) {
            flag.set(true);
        }
        MediaUploadClient api = sendClient;
        if (api != null) {
            api.cancel();
        }
        Thread thread = sendThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private static void queueRecorderDiscard() {
        queueRecorderDiscardUpTo(CAPTURE_GEN.get());
    }

    /**
     * Queues a capture discard that only applies to captures started at or
     * before {@code upToGeneration}. A stale discard (e.g. from a superseded
     * start callback) must never kill a newer recording: the single worker
     * serializes start/discard tasks, and a newer successful start raises
     * {@link #CAPTURE_GEN} past the stale discard's generation.
     */
    private static void queueRecorderDiscardUpTo(long upToGeneration) {
        try {
            WORKER.execute(
                    () -> {
                        if (CAPTURE_GEN.get() <= upToGeneration) {
                            RECORDER.discard();
                        }
                    });
        } catch (RuntimeException ignored) {
            // Worker unavailable: a later start/stop resets capture anyway.
        }
    }

    private static void clearPendingConfirm() {
        pendingConfirmAssetId = null;
        pendingConfirmDeadlineMs = 0L;
        pendingConfirmGeneration = 0L;
        pendingConfirmAnchor = null;
        pendingConfirmTimedOut = false;
    }

    /**
     * Invalidates any in-flight encode and releases the ENCODING flag so a
     * fast discard → re-record → stop sequence can encode again immediately.
     * The stale worker task still runs (single-worker FIFO) but its result
     * is generation-dropped and it cannot clear the new encode's flag.
     */
    private static void invalidateEncode() {
        ENCODE_SEQ.incrementAndGet();
        ENCODING_GEN.set(0L);
        ENCODING.set(false);
    }

    private static void releaseEncoding(long generation) {
        if (ENCODING_GEN.compareAndSet(generation, 0L)) {
            ENCODING.set(false);
        }
    }

    /** Per-tick driving: send-confirmation watch plus 30 second automatic stop. */
    public static void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        checkSendConfirmation(client);
        if (!SESSION.isRecording()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (SESSION.tick(now)) {
            encodePreviewAsync(client);
        }
    }

    public static boolean onMouseClicked(ChatScreen screen, MouseButtonEvent event, boolean doubleClick) {
        if (screen == null || event == null || event.button() != 0) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        Geometry geom = geometry(screen);
        if (SESSION.isRecording()) {
            if (geom.stop().contains(mx, my)) {
                stopRecording(client);
                return true;
            }
            if (geom.cancel().contains(mx, my)) {
                cancelRecording();
                return true;
            }
            if (geom.panel().contains(mx, my)) {
                return true;
            }
        } else if (SESSION.isPreview()) {
            if (geom.play().contains(mx, my)) {
                if (VoicePlaybackService.isPreviewPlayingForTest()) {
                    VoicePlaybackService.stopPreview();
                } else if (previewOgg != null && previewOgg.length > 0) {
                    VoicePlaybackService.playPreview(client, previewOgg, previewDurationMs);
                }
                return true;
            }
            if (geom.send().contains(mx, my)) {
                if (!SENDING.get()) {
                    send(client);
                }
                return true;
            }
            if (geom.discard().contains(mx, my)) {
                // Handler-level guard (not just the disabled look): while a
                // send/confirmation is in flight, discard does nothing. The
                // only way to abort mid-upload is closing the chat screen.
                if (!SENDING.get()) {
                    discardPreview();
                }
                return true;
            }
            if (geom.panel().contains(mx, my)) {
                return true;
            }
        }
        if (geom.button().contains(mx, my)) {
            if (SESSION.isIdle()) {
                startRecording(client);
            }
            return true;
        }
        return false;
    }

    public static void render(
            ChatScreen screen,
            EditBox chatInput,
            GuiGraphicsExtractor g,
            Font font,
            int mouseX,
            int mouseY,
            float partialTick) {
        if (screen == null || g == null || font == null) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        tick(client);
        Geometry geom = geometry(screen);
        drawVoiceButton(g, font, geom.button(), mouseX, mouseY);
        if (SESSION.isRecording()) {
            drawRecordingPanel(g, font, geom, mouseX, mouseY);
        } else if (SESSION.isPreview()) {
            drawPreviewPanel(g, font, geom, mouseX, mouseY);
        }
    }

    private static Geometry geometry(ChatScreen screen) {
        return VoiceUiLayout.geometry(
                screen.width, screen.height, SESSION.isPreview(), ChatEmojiUi.isPickerOpenForTest());
    }

    private static void drawVoiceButton(GuiGraphicsExtractor g, Font font, Rect button, int mouseX, int mouseY) {
        if (button.width() <= 0) {
            return;
        }
        boolean hovered = button.contains(mouseX, mouseY);
        boolean active = !SESSION.isIdle();
        int bg = (active || hovered) ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG;
        int outline = (active || hovered) ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
        g.fill(button.x(), button.y(), button.right(), button.bottom(), bg);
        g.outline(button.x(), button.y(), button.width(), button.height(), outline);
        String label = "声";
        int tx = button.x() + Math.max(1, (button.width() - font.width(label)) / 2);
        int ty = button.y() + Math.max(1, (button.height() - 8) / 2);
        g.text(font, label, tx, ty, McUiPalette.TEXT_PRIMARY, false);
        if (hovered && SESSION.isIdle()) {
            g.setComponentTooltipForNextFrame(
                    font,
                    List.of(Component.literal("ボイスメッセージ（最大30秒）").withStyle(ChatFormatting.GRAY)),
                    mouseX,
                    mouseY);
        }
    }

    private static void drawRecordingPanel(
            GuiGraphicsExtractor g, Font font, Geometry geom, int mouseX, int mouseY) {
        Rect panel = geom.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());
        long now = System.currentTimeMillis();
        String label = "● " + SESSION.timeLabel(now) + " / " + VoiceTime.format(VoiceSessionModel.MAX_DURATION_MS);
        int maxLabelW = Math.max(16, geom.stop().x() - panel.x() - 12);
        String shown = trimToWidth(font, label, maxLabelW);
        int dotW = font.width("● ");
        g.text(font, "●", panel.x() + 6, panel.y() + Math.max(2, (panel.height() - 8) / 2), McUiPalette.BAR_LOW, false);
        g.text(
                font,
                shown.startsWith("● ") ? shown.substring(dotW > 2 ? 2 : shown.length()) : shown,
                panel.x() + 6 + dotW,
                panel.y() + Math.max(2, (panel.height() - 8) / 2),
                McUiPalette.TEXT_PRIMARY,
                false);
        drawStoneButton(g, font, geom.stop(), "停止", geom.stop().contains(mouseX, mouseY), false);
        drawStoneButton(g, font, geom.cancel(), "取消", geom.cancel().contains(mouseX, mouseY), false);
    }

    private static void drawPreviewPanel(GuiGraphicsExtractor g, Font font, Geometry geom, int mouseX, int mouseY) {
        Rect panel = geom.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());
        drawWaveform(g, geom.waveform());
        boolean previewPlaying = VoicePlaybackService.isPreviewPlayingForTest();
        boolean encoding = previewOgg == null || previewOgg.length == 0;
        drawStoneButton(
                g,
                font,
                geom.play(),
                previewPlaying ? "■ 停止" : "▶ 再生",
                geom.play().contains(mouseX, mouseY),
                encoding && !previewPlaying);
        drawStoneButton(
                g,
                font,
                geom.send(),
                SENDING.get() ? "送信中…" : (encoding ? "準備中…" : "送信"),
                geom.send().contains(mouseX, mouseY),
                SENDING.get() || encoding);
        drawStoneButton(g, font, geom.discard(), "破棄", geom.discard().contains(mouseX, mouseY), SENDING.get());
        String duration = VoiceTime.format(Math.max(0L, previewDurationMs));
        int durationX = geom.discard().right() + 6;
        if (durationX + font.width(duration) <= panel.right() - 4) {
            int textY = geom.play().y() + Math.max(1, (geom.play().height() - 8) / 2);
            g.text(font, duration, durationX, textY, McUiPalette.TEXT_SECONDARY, false);
        }
    }

    private static void drawWaveform(GuiGraphicsExtractor g, Rect well) {
        if (well.width() <= 0 || well.height() <= 0) {
            return;
        }
        McGuiChrome.drawDarkCounter(g, well.x(), well.y(), well.width(), well.height());
        byte[] wave = previewWaveform;
        int bins = VoiceOggEncoder.WAVEFORM_BINS;
        int slotW = Math.max(1, well.width() / bins);
        int centerY = well.y() + well.height() / 2;
        int maxHalf = Math.max(1, well.height() / 2 - 1);
        for (int i = 0; i < bins; i++) {
            int value = wave != null && i < wave.length ? wave[i] & 0xFF : 0;
            int half = 1 + (int) Math.round(value / 255.0 * maxHalf);
            int x = well.x() + i * slotW;
            int barW = Math.max(1, slotW - 1);
            if (x + barW > well.right() - 1) {
                break;
            }
            g.fill(x, centerY - half, x + barW, centerY + half, McUiPalette.BAR_GOOD);
        }
    }

    private static void drawStoneButton(
            GuiGraphicsExtractor g, Font font, Rect rect, String label, boolean hovered, boolean disabled) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        int bg;
        int outline;
        int textColor;
        if (disabled) {
            bg = McUiPalette.DISABLED_BTN_BG;
            outline = McUiPalette.DISABLED_BTN_OUTLINE;
            textColor = McUiPalette.DISABLED_BTN_TEXT;
        } else {
            bg = hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
            textColor = McUiPalette.TEXT_PRIMARY;
        }
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), bg);
        g.outline(rect.x(), rect.y(), rect.width(), rect.height(), outline);
        String shown = trimToWidth(font, label, Math.max(8, rect.width() - 4));
        int tx = rect.x() + Math.max(1, (rect.width() - font.width(shown)) / 2);
        int ty = rect.y() + Math.max(1, (rect.height() - 8) / 2);
        g.text(font, shown, tx, ty, textColor, false);
    }

    private static String trimToWidth(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 0 || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    // --- Recording / preview / sending ---

    public static boolean startRecording(Minecraft client) {
        if (client == null || client.player == null || !SESSION.isIdle() || startingRecording) {
            return false;
        }
        SEND_SEQ.incrementAndGet();
        invalidateEncode();
        cancelInFlightSend();
        clearPendingConfirm();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        sendConfirmed = false;
        clearPreview();
        lastSentAssetId = null;
        lastSendError = null;
        startingRecording = true;
        long generation = SEND_SEQ.get();
        try {
            // Mic open can block; do it on the worker and only flip state on the client thread.
            WORKER.execute(
                    () -> {
                        boolean startedOk = true;
                        Throwable failure = null;
                        try {
                            RECORDER.start();
                            CAPTURE_GEN.set(generation);
                        } catch (Throwable t) {
                            startedOk = false;
                            failure = t;
                        }
                        final boolean ok = startedOk;
                        final Throwable error = failure;
                        try {
                            client.execute(
                                    () -> {
                                        startingRecording = false;
                                        if (generation != SEND_SEQ.get()) {
                                            // Stale start: only discard captures up to this
                                            // generation, never a newer recording.
                                            queueRecorderDiscardUpTo(generation);
                                            return;
                                        }
                                        if (!ok) {
                                            LOG.warn(
                                                    "voice mic start failed: {}",
                                                    error == null ? "?" : error.getClass().getSimpleName());
                                            SESSION.cancel();
                                            tell(client, VoiceMessages.MIC_UNAVAILABLE);
                                            return;
                                        }
                                        SESSION.start(System.currentTimeMillis());
                                    });
                        } catch (Throwable ignored) {
                            // Client gone: generation guard / next discard stops capture.
                        }
                    });
        } catch (RuntimeException ex) {
            startingRecording = false;
            tell(client, VoiceMessages.MIC_UNAVAILABLE);
            return false;
        }
        return true;
    }

    public static void stopRecording(Minecraft client) {
        if (!SESSION.isRecording()) {
            return;
        }
        SESSION.stop(System.currentTimeMillis());
        if (!SESSION.isPreview()) {
            return;
        }
        encodePreviewAsync(client);
    }

    public static void cancelRecording() {
        invalidateEncode();
        SESSION.cancel();
        clearPreview();
        queueRecorderDiscard();
    }

    public static void discardPreview() {
        if (SENDING.get()) {
            return;
        }
        VoicePlaybackService.stopPreview();
        SESSION.discard();
        SEND_SEQ.incrementAndGet();
        invalidateEncode();
        clearPendingConfirm();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        sendConfirmed = false;
        clearPreview();
    }

    /**
     * Stops capture (mic close + join) and encodes Opus on the worker thread;
     * the client/render thread only receives the finished preview. PCM held
     * across the hand-off is the single 30s mono buffer (≒2.9MB), never copied.
     */
    private static void encodePreviewAsync(Minecraft client) {
        if (client == null) {
            queueRecorderDiscard();
            return;
        }
        if (!ENCODING.compareAndSet(false, true)) {
            return;
        }
        long generation = ENCODE_SEQ.incrementAndGet();
        ENCODING_GEN.set(generation);
        try {
            WORKER.execute(
                    () -> {
                        int pcmCount = 0;
                        byte[] ogg = null;
                        int durationMs = 0;
                        byte[] waveform = null;
                        boolean failed = false;
                        try {
                            short[] pcm = RECORDER.stopAndSnapshot();
                            pcmCount = pcm == null ? 0 : pcm.length;
                            if (pcm == null || pcm.length == 0) {
                                failed = true;
                            } else {
                                VoiceOggEncoder.Result result = VoiceOggEncoder.encodeAll(pcm);
                                if (result.oggBytes() == null || result.oggBytes().length == 0) {
                                    failed = true;
                                } else {
                                    ogg = result.oggBytes();
                                    durationMs = result.durationMs();
                                    waveform = result.waveform();
                                }
                            }
                        } catch (Throwable t) {
                            LOG.warn("voice encode failed: {}", t.getClass().getSimpleName());
                            failed = true;
                        }
                        final int count = pcmCount;
                        final byte[] bytes = ogg;
                        final int duration = durationMs;
                        final byte[] wave = waveform;
                        final boolean failure = failed;
                        try {
                            client.execute(
                                    () -> applyEncodeResult(client, generation, count, bytes, duration, wave, failure));
                        } catch (Throwable ignored) {
                            releaseEncoding(generation);
                        }
                    });
        } catch (RuntimeException ex) {
            releaseEncoding(generation);
            SESSION.cancel();
            clearPreview();
            tell(client, VoiceMessages.RECORDING_EMPTY);
        }
    }

    private static void applyEncodeResult(
            Minecraft client,
            long generation,
            int pcmCount,
            byte[] ogg,
            int durationMs,
            byte[] waveform,
            boolean failed) {
        releaseEncoding(generation);
        if (generation != ENCODE_SEQ.get() || !SESSION.isPreview()) {
            return;
        }
        if (failed || ogg == null || ogg.length == 0) {
            SESSION.cancel();
            clearPreview();
            tell(client, VoiceMessages.RECORDING_EMPTY);
            return;
        }
        previewPcmCount = pcmCount;
        previewOgg = ogg;
        previewDurationMs = durationMs;
        previewWaveform = waveform;
    }

    public static void send(Minecraft client) {
        if (client == null || client.player == null || !SESSION.isPreview() || previewOgg == null || previewOgg.length == 0) {
            return;
        }
        if (!SENDING.compareAndSet(false, true)) {
            return;
        }
        long generation = SEND_SEQ.get();
        SENDING_GEN.set(generation);
        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        sendCancelFlag = cancelFlag;
        sendConfirmed = false;
        uploadInFlight = true;
        clearPendingConfirm();
        lastSentAssetId = null;
        lastSendError = null;
        final byte[] ogg = previewOgg.clone();
        final String subject = client.player.getUUID().toString();
        BooleanSupplier cancelledSignal =
                () -> cancelFlag.get() || Thread.currentThread().isInterrupted();
        Thread thread =
                new Thread(
                        () -> {
                            String assetId = null;
                            String code = null;
                            Throwable error = null;
                            boolean cancelled = false;
                            try {
                                List<String> gateways =
                                        MediaGatewaySetting.uploadOrder(
                                                MediaGatewayState.serverGateway(),
                                                null,
                                                MediaGatewayState.localGateway(),
                                                MediaGatewayState.localServer());
                                for (String gateway : gateways) {
                                    if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                                        cancelled = true;
                                        break;
                                    }
                                    MediaUploadClient api = null;
                                    try {
                                        api = new MediaUploadClient(gateway, 3000, 20_000);
                                        sendClient = api;
                                        String grant =
                                                sameGateway(api.baseUrl(), MediaGatewayState.serverGateway())
                                                                || (MediaGatewayState.localServer()
                                                                        && sameGateway(
                                                                                api.baseUrl(),
                                                                                MediaGatewayState.localGateway()))
                                                        ? MediaGatewayState.serverGrant()
                                                        : "";
                                        Optional<String> minted = api.issueToken(subject, grant, cancelledSignal);
                                        String token = minted.orElse(null);
                                        if (token == null || token.isBlank()) {
                                            continue;
                                        }
                                        if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                                            cancelled = true;
                                            break;
                                        }
                                        MediaUploadClient.UploadResult result =
                                                api.uploadBytes(token, ogg, "audio/ogg", cancelledSignal);
                                        if (result.ok() && result.assetId() != null && !result.assetId().isBlank()) {
                                            assetId = result.assetId();
                                        } else {
                                            code = result.code();
                                        }
                                        break;
                                    } catch (Throwable ex) {
                                        if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                                            cancelled = true;
                                            break;
                                        }
                                        // IO failure on this candidate: fall through to the next gateway.
                                        error = ex;
                                        code = null;
                                    } finally {
                                        if (sendClient == api) {
                                            sendClient = null;
                                        }
                                    }
                                }
                            } catch (Throwable t) {
                                if (cancelFlag.get() || Thread.currentThread().isInterrupted()) {
                                    cancelled = true;
                                } else {
                                    error = t;
                                }
                            }
                            final String foundAssetId = assetId;
                            final String foundCode = code;
                            final Throwable foundError = error;
                            final boolean foundCancelled = cancelled;
                            try {
                                client.execute(
                                        () ->
                                                onSendFinished(
                                                        client,
                                                        generation,
                                                        foundAssetId,
                                                        foundCode,
                                                        foundError,
                                                        foundCancelled));
                            } catch (Throwable ignored) {
                                // Client gone; generation was already invalidated by the close path.
                            }
                        },
                        "fugu-voice-upload");
        sendThread = thread;
        thread.setDaemon(true);
        thread.start();
    }

    private static void onSendFinished(
            Minecraft client,
            long generation,
            String assetId,
            String code,
            Throwable error,
            boolean cancelled) {
        uploadInFlight = false;
        sendThread = null;
        if (generation != SENDING_GEN.get()) {
            // Superseded (discarded/closed and a newer flow owns the state):
            // never touch the newer send, never run /media voice.
            return;
        }
        SENDING_GEN.set(0L);
        SENDING.set(false);
        if (cancelled || generation != SEND_SEQ.get()) {
            // Aborted by a chat close/discard mid-upload: no command, no
            // success/error line; the close path already dropped the preview.
            return;
        }
        if (assetId == null || assetId.isBlank()) {
            lastSendError = error != null ? UploadMessages.ioFailure(error) : VoiceMessages.sendFailure(code);
            tell(client, lastSendError);
            return;
        }
        // Upload succeeded: publish, then WAIT for confirmation (own [ボイス]
        // line or a server rejection) before discarding the preview. The
        // preview is retained during the whole window so a rejection or an
        // unconfirmed send can simply be retried.
        lastSentAssetId = assetId;
        lastSendError = null;
        sendConfirmed = false;
        GuiMessage anchor = chatHeadMessage(client);
        pendingConfirmAssetId = assetId;
        pendingConfirmGeneration = generation;
        pendingConfirmDeadlineMs = System.currentTimeMillis() + CONFIRM_WINDOW_MS;
        pendingConfirmAnchor = anchor;
        pendingConfirmTimedOut = false;
        SENDING_GEN.set(generation);
        SENDING.set(true);
        runCommand(client, "media voice " + assetId);
    }

    /**
     * Confirmation watch (client thread, per tick): our own {@code [ボイス]}
     * line (matched by the click command's assetId) confirms the send; a
     * server rejection line keeps the preview with an error; the 5s deadline
     * keeps the preview as "unconfirmed, resendable". No client-side success
     * line is emitted (the server already announces its outcome), which also
     * removes the old double "送信しました" notification.
     */
    private static void checkSendConfirmation(Minecraft client) {
        String assetId = pendingConfirmAssetId;
        long generation = pendingConfirmGeneration;
        if (assetId == null || generation == 0L) {
            return;
        }
        boolean late = pendingConfirmTimedOut;
        if (generation != SEND_SEQ.get() || (!late && generation != SENDING_GEN.get())) {
            clearPendingConfirm();
            if (!late) {
                SENDING_GEN.set(0L);
                SENDING.set(false);
            }
            return;
        }
        if (late && !SESSION.isPreview()) {
            // Preview was discarded/resent after the timeout: stop watching silently.
            clearPendingConfirm();
            return;
        }
        VoiceMessages.ConfirmResult scan = scanChatForConfirmation(client, assetId);
        if (scan.confirmed()) {
            clearPendingConfirm();
            SENDING_GEN.set(0L);
            SENDING.set(false);
            sendConfirmed = true;
            lastSendError = null;
            VoicePlaybackService.stopPreview();
            SESSION.cancel();
            clearPreview();
            if (late) {
                tell(client, "ボイス送信を確認しました");
            }
            return;
        }
        if (scan.rejectionText() != null) {
            clearPendingConfirm();
            SENDING_GEN.set(0L);
            SENDING.set(false);
            sendConfirmed = false;
            lastSendError = scan.rejectionText().trim();
            tell(client, "ボイス送信が拒否されました（プレビューを保持しました。再送信できます）");
            return;
        }
        if (System.currentTimeMillis() >= pendingConfirmDeadlineMs) {
            if (!late) {
                // Normal window expired: settle as unconfirmed (preview kept),
                // then keep a late watch so a slow server broadcast can still
                // confirm and discard the preview instead of inviting a resend.
                SENDING_GEN.set(0L);
                SENDING.set(false);
                sendConfirmed = false;
                lastSendError = "ボイス送信を確認できませんでした。再送信できます";
                tell(client, lastSendError);
                pendingConfirmTimedOut = true;
                pendingConfirmDeadlineMs = System.currentTimeMillis() + LATE_CONFIRM_WINDOW_MS;
            } else {
                clearPendingConfirm();
            }
        }
    }

    /**
     * Scans only messages that arrived after sending. History is newest-first
     * (index 0 = newest): the anchor is the pre-send head message, so new
     * entries are those before the anchor's current index. The range and
     * judgment themselves are pure logic in {@link VoiceMessages}.
     */
    private static VoiceMessages.ConfirmResult scanChatForConfirmation(Minecraft client, String assetId) {
        try {
            if (client.gui == null || client.gui.hud == null) {
                return VoiceMessages.ConfirmResult.NONE;
            }
            ChatComponent chat = client.gui.hud.getChat();
            if (chat == null) {
                return VoiceMessages.ConfirmResult.NONE;
            }
            List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
            if (messages == null || messages.isEmpty()) {
                return VoiceMessages.ConfirmResult.NONE;
            }
            int anchorIndex = -1;
            GuiMessage anchor = pendingConfirmAnchor;
            if (anchor != null) {
                for (int i = 0; i < messages.size(); i++) {
                    if (messages.get(i) == anchor) {
                        anchorIndex = i;
                        break;
                    }
                }
            }
            int scanCount = VoiceMessages.confirmScanCount(messages.size(), anchorIndex);
            List<VoiceMessages.ConfirmEntry> entries = new java.util.ArrayList<>(scanCount);
            for (int i = 0; i < scanCount; i++) {
                GuiMessage message = messages.get(i);
                if (message == null || message.content() == null) {
                    entries.add(new VoiceMessages.ConfirmEntry("", null));
                    continue;
                }
                entries.add(
                        new VoiceMessages.ConfirmEntry(
                                message.content().getString(), findRunCommand(message.content(), 0)));
            }
            return VoiceMessages.scanConfirm(entries, scanCount, assetId);
        } catch (Throwable ignored) {
            // Chat access is best-effort; the deadline path still settles the send.
        }
        return VoiceMessages.ConfirmResult.NONE;
    }

    private static String findRunCommand(Component component, int depth) {
        if (component == null || depth > 8) {
            return null;
        }
        ClickEvent event = component.getStyle().getClickEvent();
        if (event instanceof ClickEvent.RunCommand run) {
            return run.command();
        }
        List<Component> siblings = component.getSiblings();
        if (siblings != null) {
            for (Component sibling : siblings) {
                String nested = findRunCommand(sibling, depth + 1);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    /**
     * Current chat head (newest message, index 0), used as the pre-send
     * identity anchor. Returns null when history is empty or inaccessible;
     * the scan then falls back to considering all current entries new
     * (confirmation still requires an exact assetId match).
     */
    private static GuiMessage chatHeadMessage(Minecraft client) {
        try {
            if (client == null || client.gui == null || client.gui.hud == null) {
                return null;
            }
            ChatComponent chat = client.gui.hud.getChat();
            if (chat == null) {
                return null;
            }
            List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
            return messages == null || messages.isEmpty() ? null : messages.get(0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void clearPreview() {
        previewOgg = null;
        previewWaveform = null;
        previewDurationMs = 0;
        previewPcmCount = 0;
    }

    private static boolean sameGateway(String first, String second) {
        if (first == null || second == null) {
            return false;
        }
        return stripTrailingSlash(first).equals(stripTrailingSlash(second));
    }

    private static String stripTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private static void runCommand(Minecraft client, String commandWithoutSlash) {
        if (client != null && client.getConnection() != null) {
            client.getConnection().sendCommand(commandWithoutSlash);
        }
    }

    private static void tell(Minecraft client, String message) {
        if (client != null && client.player != null && message != null && !message.isBlank()) {
            client.player.sendSystemMessage(Component.literal("[fugu] " + message));
        }
    }

    // --- Test hooks for clientBot ---

    public static VoiceSessionModel.Phase phaseForTest() {
        return SESSION.phase();
    }

    public static boolean isRecordingForTest() {
        return SESSION.isRecording();
    }

    public static boolean isPreviewForTest() {
        return SESSION.isPreview();
    }

    public static boolean isSendingForTest() {
        return SENDING.get();
    }

    public static boolean isConfirmingForTest() {
        return pendingConfirmAssetId != null && !pendingConfirmTimedOut;
    }

    public static boolean isLateConfirmingForTest() {
        return pendingConfirmAssetId != null && pendingConfirmTimedOut;
    }

    public static boolean isSendConfirmedForTest() {
        return sendConfirmed;
    }

    public static String pendingConfirmAssetIdForTest() {
        return pendingConfirmAssetId;
    }

    public static int previewDurationMsForTest() {
        return previewDurationMs;
    }

    public static int previewPcmCountForTest() {
        return previewPcmCount;
    }

    public static int previewOggBytesForTest() {
        return previewOgg == null ? 0 : previewOgg.length;
    }

    public static String lastSentAssetIdForTest() {
        return lastSentAssetId;
    }

    public static String lastSendErrorForTest() {
        return lastSendError;
    }

    public static VoiceSessionModel sessionForTest() {
        return SESSION;
    }
}
