package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;
import dev.fugu.companion.client.media.MediaGatewaySetting;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.client.voice.VoiceOggEncoder;
import dev.fugu.companion.client.voice.VoiceSessionModel;
import dev.fugu.companion.client.voice.VoiceTime;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.media.UploadMessages;
import dev.fugu.companion.fabric.media.VoiceMessages;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import dev.fugu.companion.fabric.media.VoiceUiLayout.Geometry;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Chat voice-message UI (B-261): voice button next to the emoji button,
 * recording/preview panel above the input, upload via the media gateway.
 * Clicks are resolved before the emoji UI. Closing the chat screen (or
 * disconnecting / changing level) discards any recording or preview without
 * uploading. Uses {@link McGuiChrome}/{@link McUiPalette} stone styling.
 */
public final class ChatVoiceUi {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final VoiceSessionModel SESSION = new VoiceSessionModel();
    private static final VoiceRecorder RECORDER = new VoiceRecorder();
    private static final AtomicBoolean SENDING = new AtomicBoolean(false);
    private static final AtomicLong SEND_SEQ = new AtomicLong(0L);
    private static final AtomicLong SENDING_GEN = new AtomicLong(0L);

    private static byte[] previewOgg;
    private static byte[] previewWaveform;
    private static int previewDurationMs;
    private static int previewPcmCount;
    private static String lastSentAssetId;
    private static String lastSendError;

    private ChatVoiceUi() {}

    public static void onChatInit(ChatScreen screen, EditBox chatInput) {
        // Input width already accounts for the voice button (see ChatEmojiUi).
    }

    /** Chat screen closed: discard recording/preview immediately and never upload. */
    public static void onChatRemoved() {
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
        SENDING_GEN.set(0L);
        SENDING.set(false);
        RECORDER.discard();
        VoicePlaybackService.stopPreview();
        SESSION.cancel();
        clearPreview();
    }

    /** Per-tick driving: 30 second automatic stop while the chat screen is open. */
    public static void tick(Minecraft client) {
        if (client == null || !SESSION.isRecording()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (SESSION.tick(now)) {
            short[] pcm = RECORDER.stopAndSnapshot();
            encodePreview(client, pcm);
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
        Geometry geom = VoiceUiLayout.geometry(screen.width, screen.height, SESSION.isPreview());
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
                } else {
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
                discardPreview();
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
        Geometry geom = VoiceUiLayout.geometry(screen.width, screen.height, SESSION.isPreview());
        drawVoiceButton(g, font, geom.button(), mouseX, mouseY);
        if (SESSION.isRecording()) {
            drawRecordingPanel(g, font, geom, mouseX, mouseY);
        } else if (SESSION.isPreview()) {
            drawPreviewPanel(g, font, geom, mouseX, mouseY);
        }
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
        drawStoneButton(g, font, geom.play(), previewPlaying ? "■ 停止" : "▶ 再生", geom.play().contains(mouseX, mouseY), false);
        drawStoneButton(g, font, geom.send(), SENDING.get() ? "送信中…" : "送信", geom.send().contains(mouseX, mouseY), SENDING.get());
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
        if (client == null || client.player == null || !SESSION.isIdle()) {
            return false;
        }
        SEND_SEQ.incrementAndGet();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        clearPreview();
        lastSentAssetId = null;
        lastSendError = null;
        try {
            RECORDER.start();
        } catch (Throwable t) {
            LOG.warn("voice mic start failed: {}", t.getClass().getSimpleName());
            SESSION.cancel();
            tell(client, VoiceMessages.MIC_UNAVAILABLE);
            return false;
        }
        SESSION.start(System.currentTimeMillis());
        return true;
    }

    public static void stopRecording(Minecraft client) {
        if (!SESSION.isRecording()) {
            return;
        }
        short[] pcm = RECORDER.stopAndSnapshot();
        SESSION.stop(System.currentTimeMillis());
        if (!SESSION.isPreview()) {
            return;
        }
        encodePreview(client, pcm);
    }

    public static void cancelRecording() {
        RECORDER.discard();
        SESSION.cancel();
        clearPreview();
    }

    public static void discardPreview() {
        VoicePlaybackService.stopPreview();
        SESSION.discard();
        SEND_SEQ.incrementAndGet();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        clearPreview();
    }

    private static void encodePreview(Minecraft client, short[] pcm) {
        if (pcm == null || pcm.length == 0) {
            SESSION.cancel();
            clearPreview();
            tell(client, VoiceMessages.RECORDING_EMPTY);
            return;
        }
        previewPcmCount = pcm.length;
        try {
            VoiceOggEncoder.Result result = VoiceOggEncoder.encodeAll(pcm);
            if (result.oggBytes() == null || result.oggBytes().length == 0) {
                throw new IllegalStateException("empty ogg");
            }
            previewOgg = result.oggBytes();
            previewDurationMs = result.durationMs();
            previewWaveform = result.waveform();
        } catch (Throwable t) {
            LOG.warn("voice encode failed: {}", t.getClass().getSimpleName());
            SESSION.cancel();
            clearPreview();
            tell(client, VoiceMessages.RECORDING_EMPTY);
        }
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
        lastSentAssetId = null;
        lastSendError = null;
        final byte[] ogg = previewOgg.clone();
        final String subject = client.player.getUUID().toString();
        Thread thread =
                new Thread(
                        () -> {
                            String assetId = null;
                            String code = null;
                            Throwable error = null;
                            try {
                                List<String> gateways =
                                        MediaGatewaySetting.uploadOrder(
                                                MediaGatewayState.serverGateway(),
                                                null,
                                                MediaGatewayState.localGateway(),
                                                MediaGatewayState.localServer());
                                for (String gateway : gateways) {
                                    MediaUploadClient api = new MediaUploadClient(gateway, 3000, 20_000);
                                    String grant =
                                            sameGateway(api.baseUrl(), MediaGatewayState.serverGateway())
                                                            || (MediaGatewayState.localServer()
                                                                    && sameGateway(
                                                                            api.baseUrl(),
                                                                            MediaGatewayState.localGateway()))
                                                    ? MediaGatewayState.serverGrant()
                                                    : "";
                                    Optional<String> minted;
                                    try {
                                        minted = api.issueToken(subject, grant);
                                    } catch (Exception ex) {
                                        error = ex;
                                        continue;
                                    }
                                    String token = minted.orElse(null);
                                    if (token == null || token.isBlank()) {
                                        continue;
                                    }
                                    MediaUploadClient.UploadResult result = api.uploadBytes(token, ogg, "audio/ogg");
                                    if (result.ok() && result.assetId() != null && !result.assetId().isBlank()) {
                                        assetId = result.assetId();
                                    } else {
                                        code = result.code();
                                    }
                                    break;
                                }
                            } catch (Throwable t) {
                                error = t;
                            }
                            final String foundAssetId = assetId;
                            final String foundCode = code;
                            final Throwable foundError = error;
                            client.execute(
                                    () -> onSendFinished(client, generation, foundAssetId, foundCode, foundError));
                        },
                        "fugu-voice-upload");
        thread.setDaemon(true);
        thread.start();
    }

    private static void onSendFinished(
            Minecraft client, long generation, String assetId, String code, Throwable error) {
        if (generation != SENDING_GEN.get()) {
            return;
        }
        SENDING_GEN.set(0L);
        SENDING.set(false);
        if (generation != SEND_SEQ.get()) {
            return;
        }
        if (assetId != null && !assetId.isBlank()) {
            lastSentAssetId = assetId;
            VoicePlaybackService.stopPreview();
            SESSION.cancel();
            clearPreview();
            tell(client, "ボイスメッセージを送信しました");
            runCommand(client, "media voice " + assetId);
        } else {
            lastSendError = error != null ? UploadMessages.ioFailure(error) : VoiceMessages.sendFailure(code);
            tell(client, lastSendError);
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
