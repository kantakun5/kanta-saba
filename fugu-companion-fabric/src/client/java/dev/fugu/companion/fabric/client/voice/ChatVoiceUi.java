package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;
import dev.fugu.companion.client.media.MediaGatewaySetting;
import dev.fugu.companion.client.media.MediaGatewayState;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.BackAction;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.CloseReason;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Overlay;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.OverlayState;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.PublishOutcome;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.QueryResult;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.SendOutcome;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.State;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.TerminationEffect;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.VoiceSignals;
import dev.fugu.companion.client.voice.VoiceOggEncoder;
import dev.fugu.companion.client.voice.VoiceSessionModel;
import dev.fugu.companion.client.voice.VoiceTime;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.ChatInputIcons;
import dev.fugu.companion.fabric.client.ChatMultilineText;
import dev.fugu.companion.fabric.client.FuguCompanionClient;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.client.mixin.MultilineChatAccessor;
import dev.fugu.companion.fabric.client.mixin.MultilineScrollAccessor;
import dev.fugu.companion.fabric.media.UploadMessages;
import dev.fugu.companion.fabric.media.VoiceMessages;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import dev.fugu.companion.fabric.media.VoiceUiLayout.Geometry;
import java.util.ArrayList;
import java.util.EnumSet;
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
 * B-296 adapter between chat / the dedicated voice-message screen and the
 * recording + send ports.
 *
 * <p>The voice button no longer starts a recording in chat: it snapshots the
 * chat draft (value / cursor / highlight / multiline scroll line) and opens
 * {@link VoiceMessageScreen}. Chat rendering draws only the voice button; the
 * old in-chat recording/preview panels ({@code drawRecordingPanel} /
 * {@code drawPreviewPanel}) are kept dormant for compile compatibility with
 * the retired B-261 bot scenario and are never drawn.</p>
 *
 * <p>All voice-session state lives here (client thread): recording/preview
 * buffers, send generations ({@code SEND_SEQ} / {@code SENDING_GEN} token /
 * {@code opGen} / encode generations), the single held clip, the entry
 * snapshot and the one-shot return token. The screen renders what
 * {@link #currentSignalsForScreen(int, int)} + the L1 model resolve and only
 * executes permitted operations.</p>
 *
 * <p>Production gate: the production send port may identify a complete-match
 * candidate row in chat history, but every query/passive result is passed
 * through {@code gateQueryResult(raw, production=true)} (always UNKNOWN).
 * SENT / SENT_RETURN / re-check NOT_SENT are structurally reachable only
 * through a fake (non-production) port installed via
 * {@link #installTestPortsForTest}.</p>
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
    /** How long after publish we watch for confirmation before settling as SEND_UNKNOWN. */
    private static final long CONFIRM_WINDOW_MS = 5_000L;
    /** Conversion deadline: an encode that has not applied within 5s is abandoned. */
    private static final long ENCODING_DEADLINE_MS = 5_000L;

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
    private static Object pendingConfirmAnchor;
    private static boolean pendingConfirmTimedOut;
    /** After the normal window expires unconfirmed, keep watching this long for a late own line. */
    private static final long LATE_CONFIRM_WINDOW_MS = 60_000L;
    /** Generation owning the ENCODING flag (0 = none); stale encodes must not clear a newer encode's flag. */
    private static final java.util.concurrent.atomic.AtomicLong ENCODING_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);
    /** Capture generation of the last successful mic start (worker), for the discard generation guard. */
    private static final java.util.concurrent.atomic.AtomicLong CAPTURE_GEN =
            new java.util.concurrent.atomic.AtomicLong(0L);

    // --- B-296 L4 adapter state (client thread unless noted) ---

    /** Operation id counter (first acceptance gets 1; 0 is the unset sentinel). Never rolled back. */
    private static final AtomicLong OP_GEN = new AtomicLong(0L);
    /** opGen the upload watchdog has expired (0 = none); client-thread write, worker read via callback. */
    private static final AtomicLong EXPIRED_OP_GEN = new AtomicLong(0L);
    private static final AtomicLong SCREEN_SEQ = new AtomicLong(0L);
    private static final AtomicLong PUBLISH_ATTEMPTS = new AtomicLong(0L);

    private static volatile long currentSendOperationId;
    private static volatile long previewOperationId;
    private static volatile long uploadDeadlineMs;
    private static volatile long uploadWatchdogOpGen;
    private static volatile long encodingDeadlineMs;
    private static volatile long confirmDeadlineMs;
    private static volatile long autoWatchDeadlineMs;
    private static volatile long publishAttemptMs;
    private static volatile boolean lastSendErrorFlag;
    private static volatile boolean heldUnknown;
    private static volatile boolean recheckingFlag;
    private static volatile boolean encodingErrorFlag;
    private static volatile boolean currentHeldWritten;
    private static volatile boolean autoWatchStopped;
    private static volatile boolean productionCandidateSeen;
    private static volatile String localNotice;
    private static volatile long sessionConnGen;
    private static volatile long sessionWorldGen;
    private static volatile long previewConnGen;
    private static volatile long previewWorldGen;

    private static HeldClip heldClip;
    private static boolean heldDiscardable;
    private static DraftSnapshot entrySnapshot;
    private static ReturnToken returnToken;
    private static long expectedReturnOriginScreenId;
    private static volatile boolean transitionToVoice;
    private static VoiceMessageScreen activeVoiceScreen;
    private static boolean terminated;
    private static boolean terminatingInProgress;
    private static EnumSet<TerminationEffect> appliedExternalEffects = EnumSet.noneOf(TerminationEffect.class);
    private static OverlayState overlayState = OverlayState.none(State.IDLE);
    private static long startGenerationCapture;

    private static VoiceMessagePorts.VoiceRecorderPort recorderPort = new ProductionRecorderPort();
    private static VoiceMessagePorts.VoiceSendPort sendPort = new ProductionSendPort();
    private static VoiceMessagePorts.VoicePlaybackPort playbackPort = new ProductionPlaybackPort();
    private static VoiceMessagePorts.ClockPort clockPort = VoiceMessagePorts.systemClock();
    private static boolean testPortsInstalled;

    /** The single retained (held) clip: previous session's publish-attempted, unconfirmed send. */
    private record HeldClip(
            long operationId,
            String assetId,
            Object anchor,
            long connGen,
            long worldGen,
            byte[] ogg,
            byte[] waveform,
            int durationMs,
            int pcmCount,
            long publishAttemptMs) {}

    /** Chat draft captured at the voice-button click, restored on a normal return. */
    public record DraftSnapshot(String value, int cursorPosition, int highlightPosition, int multilineScrollLine) {}

    /** One-shot normal-return token (separate from voice operation generations). */
    private static final class ReturnToken {
        final DraftSnapshot snapshot;
        final long connGen;
        final long worldGen;
        final long originScreenId;
        boolean consumed;

        ReturnToken(DraftSnapshot snapshot, long connGen, long worldGen, long originScreenId) {
            this.snapshot = snapshot;
            this.connGen = connGen;
            this.worldGen = worldGen;
            this.originScreenId = originScreenId;
        }
    }

    private ChatVoiceUi() {}

    // --- Chat lifecycle -----------------------------------------------------

    public static void onChatInit(ChatScreen screen, EditBox chatInput) {
        if (screen == null || chatInput == null) {
            return;
        }
        ReturnToken token = returnToken;
        // One-shot: the first chat init after a return either consumes the
        // token (conditions match) or discards it (stale / mismatched).
        returnToken = null;
        long consumedOrigin = expectedReturnOriginScreenId;
        expectedReturnOriginScreenId = 0L;
        if (token == null || token.consumed) {
            return;
        }
        token.consumed = true;
        if (token.originScreenId != consumedOrigin
                || token.connGen != currentConnectionGeneration()
                || token.worldGen != currentWorldGeneration()
                || token.snapshot == null) {
            return;
        }
        restoreSnapshot(screen, chatInput, token.snapshot);
    }

    /** Restore order: raw value + onValueChange -> cursor -> highlight -> scroll clamp -> emoji recompute -> focus. */
    private static void restoreSnapshot(ChatScreen screen, EditBox chatInput, DraftSnapshot snapshot) {
        String value = snapshot.value() == null ? "" : snapshot.value();
        try {
            MultilineChatAccessor accessor = (MultilineChatAccessor) (Object) chatInput;
            accessor.fugu$setValue(value);
            accessor.fugu$onValueChange(value);
            int cursor = ChatMultilineText.floorToBoundary(value, ChatMultilineText.clampOffset(value, snapshot.cursorPosition()));
            chatInput.setCursorPosition(cursor);
            int highlight =
                    ChatMultilineText.floorToBoundary(value, ChatMultilineText.clampOffset(value, snapshot.highlightPosition()));
            chatInput.setHighlightPos(highlight);
            int lineHeight = 9;
            try {
                if (screen.getFont() != null && screen.getFont().lineHeight > 0) {
                    lineHeight = screen.getFont().lineHeight;
                }
            } catch (Throwable ignored) {
                lineHeight = 9;
            }
            int visibleRows =
                    Math.max(1, (chatInput.getHeight() - ChatMultilineText.BASE_WIDGET_HEIGHT_PX) / lineHeight + 1);
            int clamped =
                    ChatMultilineText.clampScrollWindow(
                            snapshot.multilineScrollLine(),
                            ChatMultilineText.lineCount(value),
                            ChatMultilineText.cursorLine(value, cursor),
                            visibleRows);
            try {
                ((MultilineScrollAccessor) (Object) chatInput).fugu$setMultilineScrollLine(clamped);
            } catch (Throwable ignored) {
                // Older EditBox without the duck interface: render-time clamp still applies.
            }
            ChatEmojiUi.onChatEdited(chatInput);
            chatInput.setFocused(true);
            screen.setFocused(chatInput);
        } catch (Throwable t) {
            LOG.warn("voice draft restore failed: {}", t.getClass().getSimpleName());
        }
    }

    /**
     * Chat screen closed. During the one-shot transition to the voice screen
     * nothing is discarded. On a normal close the held clip and any preview
     * are kept (pending auto-watch and an unconsumed return token only are
     * dropped); the picker was already ended by the emoji UI's own removed
     * path.
     */
    public static void onChatRemoved() {
        if (transitionToVoice) {
            return;
        }
        if (activeVoiceScreen != null) {
            return;
        }
        VoicePlaybackService.onChatRemoved(Minecraft.getInstance());
        returnToken = null;
        expectedReturnOriginScreenId = 0L;
        clearPendingConfirm();
    }

    public static void onDisconnect() {
        terminateExternal(CloseReason.DISCONNECT);
    }

    public static void onLevelChange() {
        terminateExternal(CloseReason.WORLD_CHANGE);
    }

    // --- External termination (single idempotent entrance) ------------------

    /**
     * Single entrance for external terminations (DISCONNECT / WORLD_CHANGE /
     * OTHER_SCREEN / FORCED). Effects are the L1 union difference of all
     * external reasons seen for this screen session, so a weaker reason first
     * (OTHER_SCREEN fallback from {@code removed()}) followed by DISCONNECT
     * still applies the missing held-ending effects.
     */
    public static void terminateExternal(CloseReason reason) {
        if (reason == null || VoiceMessageScreenModel.isReturnIntent(reason) || terminatingInProgress) {
            return;
        }
        terminatingInProgress = true;
        try {
            VoiceSignals signals = signalsForEffects();
            State state = VoiceMessageScreenModel.resolve(signals);
            boolean heldWrittenNow = currentHeldWritten;
            boolean hasRetainedHeld = hasParkedHeldInternal();
            boolean setHeldUnknown = VoiceMessageScreenModel.shouldSetHeldUnknownOnTerminate(reason, state, heldWrittenNow);
            EnumSet<TerminationEffect> required =
                    VoiceMessageScreenModel.effects(reason, state, heldWrittenNow, hasRetainedHeld);
            EnumSet<TerminationEffect> missing =
                    VoiceMessageScreenModel.missingEffects(appliedExternalEffects, required);
            terminated = true;
            overlayState = OverlayState.none(State.IDLE);
            for (TerminationEffect effect : missing) {
                applyTerminationEffect(effect);
            }
            appliedExternalEffects.addAll(missing);
            // Synchronous settle (idempotent; delayed callbacks settle silently via layer 2).
            if (uploadInFlight) {
                cancelInFlightSend();
                uploadInFlight = false;
                sendCancelFlag = null;
                sendThread = null;
                sendClient = null;
                EXPIRED_OP_GEN.set(0L);
                uploadDeadlineMs = 0L;
                uploadWatchdogOpGen = 0L;
            }
            SENDING.set(false);
            startingRecording = false;
            if (required.contains(TerminationEffect.END_HELD_RETENTION)) {
                // r9 §2.4: DISCONNECT/WORLD_CHANGE/FORCED clear held first, then heldUnknown=false.
                heldUnknown = false;
            } else if (setHeldUnknown) {
                // §19.1: publish-attempted SENDING terminated externally settles to SEND_UNKNOWN.
                heldUnknown = true;
            }
        } finally {
            terminatingInProgress = false;
        }
    }

    private static void applyTerminationEffect(TerminationEffect effect) {
        switch (effect) {
            case MIC_STOP_AND_DISCARD_RECORDING -> {
                startingRecording = false;
                recorderPort.discardUpTo(CAPTURE_GEN.get());
                if (SESSION.isRecording()) {
                    SESSION.cancel();
                }
                invalidateEncode();
            }
            case STOP_PREVIEW_PLAYBACK -> playbackPort.stopPreview();
            case CANCEL_IN_FLIGHT_SEND -> cancelInFlightSend();
            case DISCARD_RETURN_TOKEN -> {
                returnToken = null;
                expectedReturnOriginScreenId = 0L;
            }
            case DISCARD_ENTRY_SNAPSHOT -> entrySnapshot = null;
            case END_HELD_RETENTION -> clearHeldInternal();
            case DISCARD_UNPUBLISHED_PREVIEW -> {
                playbackPort.stopPreview();
                SESSION.cancel();
                clearPreview();
            }
            case CLEAR_PUBLISHED_CLIP -> {
                clearHeldInternal();
                SESSION.cancel();
                clearPreview();
            }
            case STOP_AUTO_WATCH -> {
                autoWatchStopped = true;
                clearPendingConfirm();
            }
            case CLOSE_SCREEN -> closeActiveScreenIfCurrent();
            case INVALIDATE_OPERATION_GENERATION -> {
                // (j): SEND_SEQ / opGen / encode generation advance; SENDING_GEN is kept for settle.
                SEND_SEQ.incrementAndGet();
                OP_GEN.incrementAndGet();
                currentSendOperationId = 0L;
                ENCODE_SEQ.incrementAndGet();
                ENCODING_GEN.set(0L);
                ENCODING.set(false);
            }
            case CREATE_RETURN_TOKEN -> {
                // Return intents only; never part of an external reason.
            }
        }
    }

    private static void closeActiveScreenIfCurrent() {
        VoiceMessageScreen screen = activeVoiceScreen;
        if (screen == null) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gui != null && client.gui.screen() == screen) {
            client.gui.setScreen(null);
        }
        if (activeVoiceScreen == screen) {
            activeVoiceScreen = null;
        }
    }

    // --- Tick driving ---------------------------------------------------------

    /** Per-tick driving: upload watchdog, encode deadline, confirmation watch, 30s automatic stop. */
    public static void tick(Minecraft client) {
        if (client == null) {
            return;
        }
        long now = clockPort.nowMs();
        checkUploadWatchdog(now);
        checkEncodingDeadline(now);
        checkSendConfirmation(client, now);
        if (!SESSION.isRecording()) {
            return;
        }
        if (SESSION.tick(now)) {
            encodePreviewAsync(client);
        }
    }

    private static void checkUploadWatchdog(long now) {
        if (!uploadInFlight || uploadWatchdogOpGen == 0L || uploadDeadlineMs <= 0L || now < uploadDeadlineMs) {
            return;
        }
        if (uploadWatchdogOpGen != currentSendOperationId) {
            return;
        }
        EXPIRED_OP_GEN.set(uploadWatchdogOpGen);
        AtomicBoolean flag = sendCancelFlag;
        if (flag != null) {
            flag.set(true);
        }
        try {
            sendPort.cancelUpload();
        } catch (Throwable ignored) {
            // Worker observes the cancel flag / disconnect regardless.
        }
        // Generations are deliberately NOT advanced here: the worker callback
        // settles via the expiredOpGen check (UPLOAD_IO_ERROR, no publish).
    }

    private static void checkEncodingDeadline(long now) {
        if (!ENCODING.get() || encodingDeadlineMs <= 0L || now < encodingDeadlineMs) {
            return;
        }
        invalidateEncode();
        SESSION.cancel();
        clearPreview();
        encodingErrorFlag = true;
        localNotice = "録音を変換できませんでした";
    }

    // --- Chat mouse: voice button only ---------------------------------------

    public static boolean onMouseClicked(ChatScreen screen, MouseButtonEvent event, boolean doubleClick) {
        return onMouseClicked(screen, event, doubleClick, null);
    }

    /**
     * Chat click entry (new 4-arg signature): the voice button hit opens the
     * dedicated screen without starting any recording or send. Kept ahead of
     * the emoji UI by the mixin; all other clicks fall through to vanilla.
     */
    public static boolean onMouseClicked(ChatScreen screen, MouseButtonEvent event, boolean doubleClick, EditBox chatInput) {
        if (screen == null || event == null || event.button() != 0) {
            return false;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.gui == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        Geometry geom = geometry(screen);
        if (geom.button().width() > 0 && geom.button().contains(mx, my)) {
            openVoiceScreen(client, chatInput);
            return true;
        }
        return false;
    }

    private static boolean openVoiceScreen(Minecraft client, EditBox chatInput) {
        if (client == null || client.gui == null) {
            return false;
        }
        entrySnapshot = captureSnapshot(chatInput);
        VoiceMessageScreen voice = new VoiceMessageScreen();
        transitionToVoice = true;
        try {
            client.gui.setScreen(voice);
        } finally {
            transitionToVoice = false;
        }
        return true;
    }

    private static DraftSnapshot captureSnapshot(EditBox input) {
        if (input == null) {
            return null;
        }
        String value = input.getValue() == null ? "" : input.getValue();
        int cursor = input.getCursorPosition();
        int highlight = cursor;
        try {
            highlight = ((MultilineChatAccessor) (Object) input).fugu$highlightPos();
        } catch (Throwable ignored) {
            highlight = cursor;
        }
        int scroll = 0;
        try {
            scroll = ((MultilineScrollAccessor) (Object) input).fugu$getMultilineScrollLine();
        } catch (Throwable ignored) {
            scroll = 0;
        }
        return new DraftSnapshot(value, cursor, highlight, scroll);
    }

    // --- Chat rendering: voice button only ------------------------------------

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
        // B-296: no recording/preview panel is drawn over chat any more; the
        // dedicated VoiceMessageScreen owns recording/preview/send UI.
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
        ChatInputIcons.drawMic(
                g, button.x(), button.y(), button.width(), button.height(), McUiPalette.TEXT_PRIMARY);
        if (hovered && SESSION.isIdle()) {
            g.setComponentTooltipForNextFrame(
                    font,
                    List.of(Component.literal("ボイスメッセージ（最大30秒）").withStyle(ChatFormatting.GRAY)),
                    mouseX,
                    mouseY);
        }
    }

    /** Dormant B-261 chat recording panel (kept for compile compatibility; never drawn in B-296). */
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

    /** Dormant B-261 chat preview panel (kept for compile compatibility; never drawn in B-296). */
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

    // --- Signals / generations ------------------------------------------------

    private static long currentConnectionGeneration() {
        try {
            return FuguCompanionClient.connectionGeneration();
        } catch (Throwable t) {
            return sessionConnGen;
        }
    }

    private static long currentWorldGeneration() {
        try {
            return FuguCompanionClient.worldGeneration();
        } catch (Throwable t) {
            return sessionWorldGen;
        }
    }

    private static boolean isConnectionWorldMismatch() {
        long conn = currentConnectionGeneration();
        long world = currentWorldGeneration();
        return (sessionConnGen != 0L && sessionConnGen != conn) || (sessionWorldGen != 0L && sessionWorldGen != world);
    }

    private static boolean hasParkedHeldInternal() {
        return heldClip != null && heldClip.operationId() != previewOperationId;
    }

    static VoiceSignals currentSignalsForScreen(int width, int height) {
        boolean playing = false;
        try {
            playing = playbackPort.isPreviewPlaying();
        } catch (Throwable ignored) {
            playing = false;
        }
        return VoiceSignals.builder()
                .connectionWorldMismatch(isConnectionWorldMismatch())
                .operationGenerationStale(false)
                .sending(SENDING.get())
                .rechecking(recheckingFlag)
                .heldUnknown(heldUnknown)
                .encoding(ENCODING.get())
                .lastSendError(lastSendErrorFlag)
                .starting(startingRecording)
                .recording(SESSION.isRecording())
                .playing(playing)
                .hasPreview(previewOgg != null && previewOgg.length > 0)
                .encodingError(encodingErrorFlag)
                .layoutInsufficient(VoiceMessageScreenModel.isLayoutInsufficient(width, height))
                .hasHeld(hasParkedHeldInternal())
                .heldWritten(currentHeldWritten)
                .build();
    }

    private static VoiceSignals signalsForEffects() {
        return currentSignalsForScreen(currentWidth(), currentHeight())
                .toBuilder()
                .connectionWorldMismatch(false)
                .build();
    }

    private static int currentWidth() {
        return activeVoiceScreen != null ? activeVoiceScreen.width : 640;
    }

    private static int currentHeight() {
        return activeVoiceScreen != null ? activeVoiceScreen.height : 360;
    }

    public static OverlayState overlayState() {
        return overlayState;
    }

    static String localNoticeForScreen() {
        return localNotice;
    }

    static byte[] previewWaveformForScreen() {
        return previewWaveform;
    }

    static boolean isRecordingForScreen() {
        return SESSION.isRecording();
    }

    static String recordingTimeLabelForScreen() {
        return SESSION.timeLabel(clockPort.nowMs());
    }

    static boolean isTerminated() {
        return terminated;
    }

    // --- Screen registration ----------------------------------------------------

    static long registerVoiceScreen(VoiceMessageScreen screen) {
        activeVoiceScreen = screen;
        terminated = false;
        terminatingInProgress = false;
        appliedExternalEffects.clear();
        overlayState = OverlayState.none(State.IDLE);
        long conn = currentConnectionGeneration();
        long world = currentWorldGeneration();
        sessionConnGen = conn;
        sessionWorldGen = world;
        // Defensive only: discard ownerless clips from another connection/world.
        // Resize / reopen within the same connection+world never discards here.
        if (heldClip != null && (heldClip.connGen() != conn || heldClip.worldGen() != world)) {
            clearHeldInternal();
            clearPendingConfirm();
            heldUnknown = false;
        }
        if (previewOgg != null
                && previewConnGen != 0L
                && (previewConnGen != conn || previewWorldGen != world)) {
            SESSION.cancel();
            clearPreview();
            lastSendErrorFlag = false;
        }
        return SCREEN_SEQ.incrementAndGet();
    }

    static void unregisterVoiceScreen(VoiceMessageScreen screen) {
        if (activeVoiceScreen == screen) {
            activeVoiceScreen = null;
        }
    }

    // --- Screen actions (package-private; the screen only calls these) ----------

    static boolean startFromScreen(Minecraft client) {
        return startRecordingInternal(client, true);
    }

    static void cancelStartingFromScreen() {
        cancelStartingInternal();
    }

    static void stopRecordingFromScreen(Minecraft client) {
        stopRecording(client);
    }

    static boolean playPreviewFromScreen(Minecraft client) {
        if (previewOgg == null || previewOgg.length == 0) {
            return false;
        }
        boolean accepted;
        try {
            accepted = playbackPort.playPreview(previewOgg, previewDurationMs);
        } catch (Throwable t) {
            accepted = false;
        }
        localNotice = accepted ? null : "再生できません";
        return accepted;
    }

    static void stopPreviewFromScreen() {
        playbackPort.stopPreview();
    }

    static boolean rerecordFromScreen(Minecraft client) {
        playbackPort.stopPreview();
        SESSION.cancel();
        clearPreview();
        clearPendingConfirm();
        lastSendErrorFlag = false;
        lastSendError = null;
        encodingErrorFlag = false;
        return startRecordingInternal(client, true);
    }

    static boolean sendFromScreen(Minecraft client) {
        VoiceSignals signals = currentSignalsForScreen(currentWidth(), currentHeight());
        return enqueueSend(client, signals);
    }

    static void recheckFromScreen(Minecraft client) {
        recheck(client);
    }

    static void openDiscardConfirmFromScreen() {
        VoiceSignals signals = currentSignalsForScreen(currentWidth(), currentHeight());
        State state = VoiceMessageScreenModel.resolve(signals);
        if (state == State.PREVIEW_PLAYING) {
            playbackPort.stopPreview();
        }
        try {
            overlayState = VoiceMessageScreenModel.openDiscardConfirm(state, signals);
        } catch (IllegalArgumentException ignored) {
            // Not a discardable state; leave the overlay closed.
        }
    }

    static void openHoldConfirmFromScreen() {
        VoiceSignals signals = currentSignalsForScreen(currentWidth(), currentHeight());
        try {
            overlayState = VoiceMessageScreenModel.openHoldConfirm(VoiceMessageScreenModel.resolve(signals));
        } catch (IllegalArgumentException ignored) {
            // Not SEND_UNKNOWN; leave the overlay closed.
        }
    }

    static void confirmDiscardFromScreen(Minecraft client) {
        if (overlayState.overlay() != Overlay.DISCARD_CONFIRM) {
            return;
        }
        playbackPort.stopPreview();
        invalidateEncode();
        SESSION.cancel();
        clearPreview();
        clearPendingConfirm();
        lastSendErrorFlag = false;
        lastSendError = null;
        encodingErrorFlag = false;
        sendConfirmed = false;
        currentSendOperationId = 0L;
        currentHeldWritten = false;
        overlayState = OverlayState.none(State.IDLE);
        requestReturnClose(CloseReason.DISCARD_CLOSE);
    }

    static void confirmHoldCloseFromScreen() {
        if (overlayState.overlay() != Overlay.HOLD_CONFIRM) {
            return;
        }
        overlayState = OverlayState.none(State.IDLE);
        requestReturnClose(CloseReason.HOLD_CLOSE);
    }

    static void cancelOverlayFromScreen() {
        overlayState = OverlayState.none(VoiceMessageScreenModel.resolve(
                currentSignalsForScreen(currentWidth(), currentHeight())));
    }

    static void onHeldNoticeClicked(Minecraft client) {
        HeldClip held = heldClip;
        if (held == null) {
            return;
        }
        boolean current = held.operationId() == currentSendOperationId || held.operationId() == previewOperationId;
        if (current && (heldUnknown || SENDING.get())) {
            recheck(client);
            return;
        }
        if (!current && heldDiscardable) {
            clearHeldInternal();
            heldUnknown = false;
            localNotice = "保留を破棄しました";
            return;
        }
        recheck(client);
    }

    /** Back/Esc dispatch per L1 {@link VoiceMessageScreenModel#resolveBack}. */
    static boolean handleBackFromScreen(Minecraft client) {
        VoiceSignals signals = currentSignalsForScreen(currentWidth(), currentHeight());
        State state = VoiceMessageScreenModel.resolve(signals);
        BackAction action = VoiceMessageScreenModel.resolveBack(state, overlayState, signals);
        switch (action) {
            case RETURN_TO_CHAT -> {
                return requestReturnClose(CloseReason.RETURN_TO_CHAT);
            }
            case CANCEL_STARTING -> {
                cancelStartingInternal();
                return true;
            }
            case STOP_RECORDING -> {
                stopRecording(client);
                return true;
            }
            case OPEN_DISCARD_CONFIRM -> {
                openDiscardConfirmFromScreen();
                return true;
            }
            case STOP_AND_OPEN_DISCARD_CONFIRM -> {
                playbackPort.stopPreview();
                openDiscardConfirmFromScreen();
                return true;
            }
            case OPEN_HOLD_CONFIRM -> {
                openHoldConfirmFromScreen();
                return true;
            }
            case CANCEL_OVERLAY -> {
                cancelOverlayFromScreen();
                return true;
            }
            case REJECTED -> {
                localNotice =
                        state == State.ENCODING
                                ? VoiceMessageScreenModel.ENCODING_IN_PROGRESS_NOTICE
                                : state == State.SENDING ? "送信中です" : "確認中です";
                return true;
            }
        }
        return true;
    }

    // --- Normal returns (RETURN_TO_CHAT / SENT_RETURN / HOLD_CLOSE / DISCARD_CLOSE) ---

    static boolean requestReturnClose(CloseReason reason) {
        VoiceMessageScreen screen = activeVoiceScreen;
        if (screen == null || screen.isCloseHandled()) {
            return false;
        }
        screen.markCloseHandled();
        State state = VoiceMessageScreenModel.resolve(signalsForEffects());
        EnumSet<TerminationEffect> fx =
                VoiceMessageScreenModel.effects(reason, state, currentHeldWritten, hasParkedHeldInternal());
        if (fx.contains(TerminationEffect.STOP_PREVIEW_PLAYBACK)) {
            playbackPort.stopPreview();
        }
        if (fx.contains(TerminationEffect.MIC_STOP_AND_DISCARD_RECORDING)) {
            startingRecording = false;
            recorderPort.discardUpTo(CAPTURE_GEN.get());
            SESSION.cancel();
        }
        if (fx.contains(TerminationEffect.CLEAR_PUBLISHED_CLIP)) {
            clearHeldInternal();
            SESSION.cancel();
            clearPreview();
            currentSendOperationId = 0L;
        }
        if (fx.contains(TerminationEffect.DISCARD_UNPUBLISHED_PREVIEW)) {
            SESSION.cancel();
            clearPreview();
        }
        if (fx.contains(TerminationEffect.END_HELD_RETENTION)) {
            clearHeldInternal();
        }
        if (reason == CloseReason.HOLD_CLOSE) {
            parkCurrentHeld();
        }
        if (fx.contains(TerminationEffect.CREATE_RETURN_TOKEN) && entrySnapshot != null) {
            returnToken =
                    new ReturnToken(
                            entrySnapshot,
                            currentConnectionGeneration(),
                            currentWorldGeneration(),
                            screen.screenInstanceId());
            expectedReturnOriginScreenId = screen.screenInstanceId();
            entrySnapshot = null;
        }
        overlayState = OverlayState.none(State.IDLE);
        Minecraft client = Minecraft.getInstance();
        if (client != null && client.gui != null && client.gui.screen() == screen) {
            client.gui.setScreen(new ChatScreen("", false));
            if (returnToken != null) {
                // Unconsumed (init chain did not take it): discard the one-shot token.
                returnToken = null;
                expectedReturnOriginScreenId = 0L;
            }
        }
        if (activeVoiceScreen == screen) {
            activeVoiceScreen = null;
        }
        return true;
    }

    /** Parks the current session's clip into the held slot and resets the session to IDLE. */
    private static void parkCurrentHeld() {
        heldUnknown = false;
        SENDING.set(false);
        SENDING_GEN.set(0L);
        clearPendingConfirm();
        autoWatchStopped = true;
        SESSION.cancel();
        clearPreview();
        currentSendOperationId = 0L;
        currentHeldWritten = false;
        lastSendErrorFlag = false;
    }

    // --- Recording --------------------------------------------------------------

    public static boolean startRecording(Minecraft client) {
        // Legacy dormant entry (old chat panel): kept for compile compatibility.
        return startRecordingInternal(client, false);
    }

    private static boolean startRecordingInternal(Minecraft client, boolean checkLayout) {
        if (client == null || client.player == null) {
            return false;
        }
        VoiceSignals signals = currentSignalsForScreen(currentWidth(), currentHeight());
        if (VoiceMessageScreenModel.resolve(signals) != State.IDLE || startingRecording) {
            return false;
        }
        if (checkLayout && signals.layoutInsufficient()) {
            return false;
        }
        lastSendErrorFlag = false;
        lastSendError = null;
        encodingErrorFlag = false;
        localNotice = null;
        sendConfirmed = false;
        SEND_SEQ.incrementAndGet();
        long generation = SEND_SEQ.get();
        startGenerationCapture = generation;
        invalidateEncode();
        clearPendingConfirm();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        uploadInFlight = false;
        currentHeldWritten = false;
        currentSendOperationId = 0L;
        SESSION.cancel();
        clearPreview();
        startingRecording = true;
        long accConn = currentConnectionGeneration();
        long accWorld = currentWorldGeneration();
        sessionConnGen = accConn;
        sessionWorldGen = accWorld;
        previewConnGen = accConn;
        previewWorldGen = accWorld;
        try {
            recorderPort.startAsync(
                    (ok, error) -> applyStartResult(generation, accConn, accWorld, ok, error));
        } catch (Throwable t) {
            startingRecording = false;
            localNotice = VoiceMessages.MIC_UNAVAILABLE;
            return false;
        }
        return true;
    }

    private static void applyStartResult(long generation, long accConn, long accWorld, boolean ok, Throwable error) {
        startingRecording = false;
        if (generation != SEND_SEQ.get()) {
            recorderPort.discardUpTo(generation);
            return;
        }
        if (!ok) {
            LOG.warn(
                    "voice mic start failed: {}",
                    error == null ? "?" : error.getClass().getSimpleName());
            SESSION.cancel();
            localNotice = VoiceMessages.MIC_UNAVAILABLE;
            return;
        }
        if (accConn != currentConnectionGeneration() || accWorld != currentWorldGeneration()) {
            recorderPort.discardUpTo(generation);
            return;
        }
        VoiceMessageScreen screen = activeVoiceScreen;
        if (screen != null && VoiceMessageScreenModel.isLayoutInsufficient(screen.width, screen.height)) {
            recorderPort.discardUpTo(generation);
            localNotice = VoiceMessageScreenModel.LAYOUT_TOO_SMALL_NOTICE;
            return;
        }
        CAPTURE_GEN.set(generation);
        SESSION.start(clockPort.nowMs());
        localNotice = null;
    }

    private static void cancelStartingInternal() {
        SEND_SEQ.incrementAndGet();
        startingRecording = false;
        recorderPort.discardUpTo(startGenerationCapture);
        SESSION.cancel();
    }

    public static void stopRecording(Minecraft client) {
        if (!SESSION.isRecording()) {
            return;
        }
        SESSION.stop(clockPort.nowMs());
        if (!SESSION.isPreview()) {
            return;
        }
        encodePreviewAsync(client);
    }

    public static void cancelRecording() {
        // Legacy dormant entry (old chat panel).
        invalidateEncode();
        startingRecording = false;
        SESSION.cancel();
        clearPreview();
        recorderPort.discardUpTo(CAPTURE_GEN.get());
    }

    public static void discardPreview() {
        // Legacy dormant entry (old chat panel): never while sending.
        if (SENDING.get()) {
            return;
        }
        playbackPort.stopPreview();
        SESSION.discard();
        SEND_SEQ.incrementAndGet();
        invalidateEncode();
        clearPendingConfirm();
        SENDING_GEN.set(0L);
        SENDING.set(false);
        sendConfirmed = false;
        clearPreview();
        lastSendErrorFlag = false;
        currentSendOperationId = 0L;
        currentHeldWritten = false;
    }

    /**
     * Stops capture (mic close + join) and encodes Opus via the recorder port;
     * only the finished preview is applied on the client thread.
     */
    private static void encodePreviewAsync(Minecraft client) {
        if (client == null) {
            recorderPort.discardUpTo(CAPTURE_GEN.get());
            return;
        }
        if (!ENCODING.compareAndSet(false, true)) {
            return;
        }
        long generation = ENCODE_SEQ.incrementAndGet();
        ENCODING_GEN.set(generation);
        encodingDeadlineMs = clockPort.nowMs() + ENCODING_DEADLINE_MS;
        try {
            recorderPort.stopAndEncodeAsync(result -> applyEncodeResult(generation, result));
        } catch (Throwable t) {
            releaseEncoding(generation);
            SESSION.cancel();
            clearPreview();
            encodingErrorFlag = true;
            localNotice = "録音を変換できませんでした";
        }
    }

    private static void applyEncodeResult(long generation, VoiceMessagePorts.EncodeResult result) {
        releaseEncoding(generation);
        encodingDeadlineMs = 0L;
        if (generation != ENCODE_SEQ.get() || !SESSION.isPreview()) {
            return;
        }
        if (result == null || result.failed() || result.ogg() == null || result.ogg().length == 0) {
            int pcm = result == null ? 0 : result.pcmCount();
            SESSION.cancel();
            clearPreview();
            encodingErrorFlag = true;
            localNotice = pcm <= 0 ? "録音されていません" : "録音を変換できませんでした";
            return;
        }
        previewPcmCount = result.pcmCount();
        previewOgg = result.ogg();
        previewDurationMs = result.durationMs();
        previewWaveform = result.waveform();
        previewConnGen = currentConnectionGeneration();
        previewWorldGen = currentWorldGeneration();
        previewOperationId = 0L;
        encodingErrorFlag = false;
        lastSendErrorFlag = false;
        localNotice = null;
    }

    // --- Sending ------------------------------------------------------------------

    public static void send(Minecraft client) {
        // Legacy dormant entry (old chat panel); the screen uses sendFromScreen.
        sendFromScreen(client);
    }

    private static boolean enqueueSend(Minecraft client, VoiceSignals signals) {
        if (client == null || client.player == null) {
            return false;
        }
        if (!VoiceMessageScreenModel.canSend(signals)) {
            return false;
        }
        if (previewOgg == null || previewOgg.length == 0) {
            return false;
        }
        if (!SENDING.compareAndSet(false, true)) {
            return false;
        }
        // Sending from preview playback stops playback first.
        playbackPort.stopPreview();
        long prevSendingGen = SENDING_GEN.get();
        Thread prevThread = sendThread;
        AtomicBoolean prevFlag = sendCancelFlag;
        long prevDeadline = uploadDeadlineMs;
        long prevExpired = EXPIRED_OP_GEN.get();
        long prevOpGen = currentSendOperationId;
        try {
            byte[] ogg = previewOgg.clone();
            long opGen = OP_GEN.incrementAndGet();
            currentSendOperationId = opGen;
            long seq = SEND_SEQ.incrementAndGet();
            long token = SENDING_GEN.incrementAndGet();
            AtomicBoolean cancelFlag = new AtomicBoolean(false);
            sendCancelFlag = cancelFlag;
            sendConfirmed = false;
            lastSentAssetId = null;
            lastSendError = null;
            lastSendErrorFlag = false;
            encodingErrorFlag = false;
            localNotice = null;
            clearPendingConfirm();
            autoWatchStopped = false;
            currentHeldWritten = false;
            heldUnknown = false;
            long accConn = currentConnectionGeneration();
            long accWorld = currentWorldGeneration();
            sessionConnGen = accConn;
            sessionWorldGen = accWorld;
            VoiceMessagePorts.VoiceSendPort port = sendPort;
            VoiceMessagePorts.SendPlan plan = port.prepare();
            EXPIRED_OP_GEN.set(0L);
            uploadWatchdogOpGen = opGen;
            uploadDeadlineMs = VoiceMessagePorts.uploadDeadlineMs(clockPort.nowMs(), plan.candidateCount());
            uploadInFlight = true;
            String subject = client.player.getUUID().toString();
            BooleanSupplier cancelledSignal =
                    () -> cancelFlag.get() || Thread.currentThread().isInterrupted();
            port.upload(
                    plan,
                    opGen,
                    ogg,
                    subject,
                    cancelledSignal,
                    finished -> onUploadFinished(client, token, seq, opGen, accConn, accWorld, cancelFlag, finished));
            return true;
        } catch (Throwable t) {
            // Thread-start / clone / prepare failure: roll every acceptance
            // field back (the opGen counter itself is never decremented).
            currentSendOperationId = prevOpGen;
            sendCancelFlag = prevFlag;
            sendThread = prevThread;
            sendClient = null;
            SENDING_GEN.set(prevSendingGen);
            EXPIRED_OP_GEN.set(prevExpired);
            uploadDeadlineMs = prevDeadline;
            uploadWatchdogOpGen = prevOpGen;
            uploadInFlight = false;
            try {
                sendPort.cancelUpload();
            } catch (Throwable ignored) {
                // best effort
            }
            SENDING.set(false);
            currentHeldWritten = false;
            localNotice = "送信を開始できませんでした";
            return false;
        }
    }

    private static void settleStaleCallback(AtomicBoolean cancelFlag) {
        uploadInFlight = false;
        if (sendCancelFlag == cancelFlag) {
            sendCancelFlag = null;
            sendThread = null;
            sendClient = null;
        }
        EXPIRED_OP_GEN.set(0L);
        uploadDeadlineMs = 0L;
        uploadWatchdogOpGen = 0L;
        SENDING.set(false);
    }

    private static void onUploadFinished(
            Minecraft client,
            long token,
            long seq,
            long opGen,
            long accConn,
            long accWorld,
            AtomicBoolean cancelFlag,
            VoiceMessagePorts.UploadFinished finished) {
        if (token != SENDING_GEN.get()) {
            // Layer 1: superseded token — ignore completely, never touch the new owner.
            return;
        }
        boolean stale =
                seq != SEND_SEQ.get()
                        || opGen != currentSendOperationId
                        || accConn != currentConnectionGeneration()
                        || accWorld != currentWorldGeneration();
        if (stale) {
            // Layer 2: owner clear + settle, silently (no publish).
            settleStaleCallback(cancelFlag);
            return;
        }
        boolean expired = EXPIRED_OP_GEN.get() == opGen;
        uploadInFlight = false;
        if (sendCancelFlag == cancelFlag) {
            sendCancelFlag = null;
            sendThread = null;
            sendClient = null;
        }
        EXPIRED_OP_GEN.set(0L);
        uploadDeadlineMs = 0L;
        uploadWatchdogOpGen = 0L;
        SendOutcome outcome =
                finished == null || finished.outcome() == null ? SendOutcome.UPLOAD_IO_ERROR : finished.outcome();
        String assetId = finished == null ? null : finished.assetId();
        String detail = finished == null ? null : finished.detail();
        if (expired) {
            outcome = SendOutcome.UPLOAD_IO_ERROR;
        } else if (outcome == SendOutcome.UPLOADED && (assetId == null || assetId.isBlank())) {
            outcome = SendOutcome.UPLOAD_OK_EMPTY_ID;
        }
        VoiceMessageScreenModel.AfterUploadOutcome after =
                VoiceMessageScreenModel.resolveAfterUploadOutcome(outcome);
        if (!after.proceedToPublish()) {
            SENDING.set(false);
            SENDING_GEN.set(0L);
            lastSendErrorFlag = true;
            lastSendError = detail != null && !detail.isBlank() ? detail : VoiceMessages.sendFailure(null);
            localNotice = "送信に失敗しました（未送信）";
            return;
        }
        publishAfterUpload(client, token, seq, opGen, accConn, accWorld, assetId);
    }

    private static void publishAfterUpload(
            Minecraft client, long token, long seq, long opGen, long accConn, long accWorld, String assetId) {
        boolean connected =
                client != null
                        && client.getConnection() != null
                        && accConn == currentConnectionGeneration()
                        && accWorld == currentWorldGeneration()
                        && seq == SEND_SEQ.get()
                        && opGen == currentSendOperationId;
        if (!connected) {
            settleNotInjectedCertain();
            return;
        }
        VoiceMessagePorts.AnchorCapture capture;
        try {
            capture = sendPort.captureAnchor();
        } catch (Throwable t) {
            capture = VoiceMessagePorts.AnchorCapture.failed();
        }
        if (capture == null || !capture.success()) {
            // Anchor capture failed before any publish call: certainly not
            // sent. No held/pending/watch is created; an existing held is
            // cleared and the preview is kept (Dot supplement 2).
            clearHeldInternal();
            settleNotInjectedCertain();
            return;
        }
        long now = clockPort.nowMs();
        // Held/pending write (publish attempt follows immediately below).
        heldClip =
                new HeldClip(
                        opGen,
                        assetId,
                        capture.anchor(),
                        accConn,
                        accWorld,
                        previewOgg == null ? null : previewOgg.clone(),
                        previewWaveform,
                        previewDurationMs,
                        previewPcmCount,
                        now);
        currentHeldWritten = true;
        heldDiscardable = false;
        previewOperationId = opGen;
        pendingConfirmAssetId = assetId;
        pendingConfirmGeneration = seq;
        pendingConfirmAnchor = capture.anchor();
        pendingConfirmTimedOut = false;
        publishAttemptMs = now;
        lastSentAssetId = assetId;
        lastSendError = null;
        PUBLISH_ATTEMPTS.incrementAndGet();
        boolean threw = false;
        try {
            sendPort.invokePublishCommand(assetId);
        } catch (Throwable t) {
            threw = true;
        }
        PublishOutcome outcome = VoiceMessageScreenModel.classifyPublish(true, true, true, threw);
        if (outcome == PublishOutcome.INJECTED) {
            SENDING.set(true);
            SENDING_GEN.set(token);
            confirmDeadlineMs = now + CONFIRM_WINDOW_MS;
            pendingConfirmDeadlineMs = confirmDeadlineMs;
            autoWatchDeadlineMs = now + LATE_CONFIRM_WINDOW_MS;
            autoWatchStopped = false;
            lastSendErrorFlag = false;
        } else if (outcome == PublishOutcome.NOT_INJECTED_CERTAIN) {
            clearHeldInternal();
            clearPendingConfirm();
            SENDING.set(false);
            SENDING_GEN.set(0L);
            heldUnknown = false;
            lastSendErrorFlag = true;
            lastSendError = VoiceMessages.sendFailure(null);
            localNotice = "送信に失敗しました（未送信）";
        } else {
            // INJECTION_UNKNOWN: exception after the publish call. Held is kept.
            SENDING.set(false);
            SENDING_GEN.set(0L);
            heldUnknown = true;
            pendingConfirmTimedOut = true;
            pendingConfirmDeadlineMs = now + LATE_CONFIRM_WINDOW_MS;
            autoWatchDeadlineMs = now + LATE_CONFIRM_WINDOW_MS;
        }
    }

    private static void settleNotInjectedCertain() {
        clearPendingConfirm();
        SENDING.set(false);
        SENDING_GEN.set(0L);
        heldUnknown = false;
        lastSendErrorFlag = true;
        lastSendError = VoiceMessages.sendFailure(null);
        localNotice = "送信に失敗しました（未送信）";
    }

    /**
     * Confirmation watch (client thread, per tick): passive query (always
     * gated UNKNOWN in production), the 5s confirm window, and the 60s
     * delayedwatch. At +60s only the pending watch ends; the held clip is
     * kept for manual re-check.
     */
    private static void checkSendConfirmation(Minecraft client, long now) {
        String assetId = pendingConfirmAssetId;
        if (assetId == null) {
            return;
        }
        long generation = pendingConfirmGeneration;
        if (generation != 0L && generation != SEND_SEQ.get()) {
            clearPendingConfirm();
            if (SENDING.get() && !heldUnknown) {
                SENDING_GEN.set(0L);
                SENDING.set(false);
            }
            return;
        }
        if (!autoWatchStopped && heldClip != null) {
            QueryResult raw;
            try {
                raw = sendPort.query(heldClip.operationId(), assetId);
            } catch (Throwable t) {
                raw = QueryResult.UNKNOWN;
            }
            if (raw == QueryResult.SENT) {
                productionCandidateSeen = true;
            }
            QueryResult gated = VoiceMessageScreenModel.gateQueryResult(raw, sendPort.production());
            if (gated != QueryResult.UNKNOWN) {
                applyGatedQueryResult(client, gated);
                return;
            }
        }
        boolean latePhase = pendingConfirmTimedOut || heldUnknown;
        if (!latePhase && SENDING.get() && confirmDeadlineMs > 0L && now >= confirmDeadlineMs) {
            SENDING_GEN.set(0L);
            SENDING.set(false);
            heldUnknown = true;
            pendingConfirmTimedOut = true;
            pendingConfirmDeadlineMs = now + LATE_CONFIRM_WINDOW_MS;
            localNotice = null;
        }
        if (!autoWatchStopped && autoWatchDeadlineMs > 0L && now >= autoWatchDeadlineMs) {
            clearPendingConfirm();
            autoWatchStopped = true;
        }
    }

    private static void recheck(Minecraft client) {
        HeldClip held = heldClip;
        if (held == null || recheckingFlag) {
            return;
        }
        recheckingFlag = true;
        try {
            QueryResult raw = sendPort.query(held.operationId(), held.assetId());
            QueryResult gated = VoiceMessageScreenModel.gateQueryResult(raw, sendPort.production());
            applyGatedQueryResult(client, gated);
        } catch (Throwable ignored) {
            // Query failure stays UNKNOWN.
        } finally {
            recheckingFlag = false;
        }
    }

    private static boolean isCurrentHeld(HeldClip held) {
        return held.operationId() == currentSendOperationId || held.operationId() == previewOperationId;
    }

    private static void applyGatedQueryResult(Minecraft client, QueryResult gated) {
        HeldClip held = heldClip;
        if (held == null || gated == QueryResult.UNKNOWN) {
            return;
        }
        if (isCurrentHeld(held)) {
            VoiceMessageScreenModel.AfterQuery after =
                    VoiceMessageScreenModel.resolveAfterQuery(gated, sendPort.production());
            if (after.sentReturn()) {
                applySentReturn(client);
            } else if (after.nextState() == State.PREVIEW) {
                // NOT_SENT (fake only): back to a resendable preview, held cleared.
                heldUnknown = false;
                SENDING.set(false);
                SENDING_GEN.set(0L);
                clearHeldInternal();
                clearPendingConfirm();
                lastSendErrorFlag = false;
                localNotice = "未送信が確定しました";
            }
            return;
        }
        // Parked held (previous session): update the held slot only.
        if (gated == QueryResult.SENT) {
            if (held.operationId() == previewOperationId && previewOperationId != 0L) {
                applySentReturn(client);
            } else {
                clearHeldInternal();
                heldUnknown = false;
                localNotice = "保留は送信済みでした";
            }
        } else if (gated == QueryResult.NOT_SENT) {
            if (held.operationId() == previewOperationId && previewOperationId != 0L && previewOgg != null) {
                // Same clip already lives in the preview fields.
                heldUnknown = false;
                SENDING.set(false);
                SENDING_GEN.set(0L);
                clearHeldInternal();
                clearPendingConfirm();
                lastSendErrorFlag = false;
                localNotice = "未送信が確定しました";
            } else if (previewOgg == null && SESSION.isIdle()) {
                previewOgg = held.ogg();
                previewWaveform = held.waveform();
                previewDurationMs = held.durationMs();
                previewPcmCount = held.pcmCount();
                previewConnGen = held.connGen();
                previewWorldGen = held.worldGen();
                previewOperationId = 0L;
                clearHeldInternal();
                heldUnknown = false;
                localNotice = "未送信が確定しました";
            } else {
                heldDiscardable = true;
                localNotice = "保留は未送信です（破棄はこの表示をクリック）";
            }
        }
    }

    /** Fake-port SENT only (production is gated to UNKNOWN upstream): clear clip, return to chat. */
    private static void applySentReturn(Minecraft client) {
        boolean fake = !sendPort.production();
        heldUnknown = false;
        SENDING.set(false);
        SENDING_GEN.set(0L);
        clearPendingConfirm();
        playbackPort.stopPreview();
        SESSION.cancel();
        clearPreview();
        clearHeldInternal();
        currentSendOperationId = 0L;
        currentHeldWritten = false;
        sendConfirmed = true;
        lastSendErrorFlag = false;
        lastSendError = null;
        if (fake && client != null) {
            tell(client, "音声メッセージを送信しました");
        }
        if (activeVoiceScreen != null) {
            requestReturnClose(CloseReason.SENT_RETURN);
        }
    }

    // --- Internal helpers ---------------------------------------------------------

    /** Cancels the in-flight upload (if any): cancel flag + port cancel + worker thread interrupt. */
    private static void cancelInFlightSend() {
        AtomicBoolean flag = sendCancelFlag;
        if (flag != null) {
            flag.set(true);
        }
        try {
            sendPort.cancelUpload();
        } catch (Throwable ignored) {
            // best effort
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
        confirmDeadlineMs = 0L;
        autoWatchDeadlineMs = 0L;
    }

    /** Clears only the held clip (never the pending watch fields); also releases the (h) stop flag. */
    private static void clearHeldInternal() {
        if (heldClip != null && heldClip.operationId() == previewOperationId) {
            previewOperationId = 0L;
        }
        heldClip = null;
        heldDiscardable = false;
        autoWatchStopped = false;
    }

    /**
     * Invalidates any in-flight encode and releases the ENCODING flag so a
     * fast discard → re-record → stop sequence can encode again immediately.
     */
    private static void invalidateEncode() {
        ENCODE_SEQ.incrementAndGet();
        ENCODING_GEN.set(0L);
        ENCODING.set(false);
        encodingDeadlineMs = 0L;
    }

    private static void releaseEncoding(long generation) {
        if (ENCODING_GEN.compareAndSet(generation, 0L)) {
            ENCODING.set(false);
        }
    }

    private static void clearPreview() {
        previewOgg = null;
        previewWaveform = null;
        previewDurationMs = 0;
        previewPcmCount = 0;
        previewOperationId = 0L;
        previewConnGen = 0L;
        previewWorldGen = 0L;
    }

    /**
     * Scans only messages that arrived after sending. History is newest-first
     * (index 0 = newest): the anchor is the pre-send head message, so new
     * entries are those before the anchor's current index. The range and
     * judgment themselves are pure logic in {@link VoiceMessages}. Used only
     * for candidate identification in production (gated UNKNOWN); the fake
     * port answers from its own state instead.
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
            GuiMessage anchor = pendingConfirmAnchor instanceof GuiMessage gm ? gm : null;
            if (anchor != null) {
                for (int i = 0; i < messages.size(); i++) {
                    if (messages.get(i) == anchor) {
                        anchorIndex = i;
                        break;
                    }
                }
            }
            int scanCount = VoiceMessages.confirmScanCount(messages.size(), anchorIndex);
            List<VoiceMessages.ConfirmEntry> entries = new ArrayList<>(scanCount);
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
     * Strict chat-head capture for the publish step: failure (inaccessible
     * chat) is distinguished from a legitimate empty-history {@code null}
     * anchor. The old swallow-everything {@link #chatHeadMessage} must not be
     * reused for publish ordering.
     */
    private static VoiceMessagePorts.AnchorCapture chatHeadMessageStrict(Minecraft client) {
        try {
            if (client == null || client.gui == null || client.gui.hud == null) {
                return VoiceMessagePorts.AnchorCapture.failed();
            }
            ChatComponent chat = client.gui.hud.getChat();
            if (chat == null) {
                return VoiceMessagePorts.AnchorCapture.failed();
            }
            List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
            if (messages == null) {
                return VoiceMessagePorts.AnchorCapture.failed();
            }
            return VoiceMessagePorts.AnchorCapture.ok(messages.isEmpty() ? null : messages.get(0));
        } catch (Throwable ignored) {
            return VoiceMessagePorts.AnchorCapture.failed();
        }
    }

    /** Legacy best-effort head lookup (dormant; publish uses the strict variant above). */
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

    // --- Test hooks -------------------------------------------------------------

    /**
     * Installs fake ports for tests (L5). While a fake send port is installed
     * the production {@link MediaUploadClient} is never constructed. Any
     * {@code null} argument keeps the current port.
     */
    public static void installTestPortsForTest(
            VoiceMessagePorts.VoiceRecorderPort recorder,
            VoiceMessagePorts.VoiceSendPort send,
            VoiceMessagePorts.VoicePlaybackPort playback,
            VoiceMessagePorts.ClockPort clock) {
        if (recorder != null) {
            recorderPort = recorder;
        }
        if (send != null) {
            sendPort = send;
        }
        if (playback != null) {
            playbackPort = playback;
        }
        if (clock != null) {
            clockPort = clock;
        }
        testPortsInstalled = true;
    }

    /** Convenience overload: recorder + send fakes, production playback/clock kept. */
    public static void installTestPortsForTest(
            VoiceMessagePorts.VoiceRecorderPort recorder, VoiceMessagePorts.VoiceSendPort send) {
        installTestPortsForTest(recorder, send, null, null);
    }

    /** Restores production ports and resets adapter state (FORCED termination first). */
    public static void clearTestPortsForTest() {
        try {
            terminateExternal(CloseReason.FORCED);
        } catch (Throwable ignored) {
            // best effort reset below
        }
        recorderPort = new ProductionRecorderPort();
        sendPort = new ProductionSendPort();
        playbackPort = new ProductionPlaybackPort();
        clockPort = VoiceMessagePorts.systemClock();
        testPortsInstalled = false;
        overlayState = OverlayState.none(State.IDLE);
        localNotice = null;
        terminated = false;
        terminatingInProgress = false;
        appliedExternalEffects.clear();
        heldClip = null;
        heldDiscardable = false;
        entrySnapshot = null;
        returnToken = null;
        expectedReturnOriginScreenId = 0L;
        SENDING.set(false);
        SENDING_GEN.set(0L);
        uploadInFlight = false;
        sendThread = null;
        sendCancelFlag = null;
        sendClient = null;
        EXPIRED_OP_GEN.set(0L);
        uploadDeadlineMs = 0L;
        uploadWatchdogOpGen = 0L;
        currentSendOperationId = 0L;
        currentHeldWritten = false;
        heldUnknown = false;
        recheckingFlag = false;
        lastSendErrorFlag = false;
        encodingErrorFlag = false;
        sendConfirmed = false;
        productionCandidateSeen = false;
        PUBLISH_ATTEMPTS.set(0L);
        activeVoiceScreen = null;
        transitionToVoice = false;
        SESSION.cancel();
        clearPreview();
        invalidateEncode();
        startingRecording = false;
        clearPendingConfirm();
    }

    public static boolean isTestPortsInstalledForTest() {
        return testPortsInstalled;
    }

    public static boolean isProductionSendPortForTest() {
        return sendPort.production();
    }

    public static long publishAttemptsForTest() {
        return PUBLISH_ATTEMPTS.get();
    }

    public static void resetPublishAttemptsForTest() {
        PUBLISH_ATTEMPTS.set(0L);
    }

    public static State currentStateForTest() {
        return VoiceMessageScreenModel.resolve(currentSignalsForScreen(currentWidth(), currentHeight()));
    }

    public static VoiceSignals signalsForTest() {
        return currentSignalsForScreen(currentWidth(), currentHeight());
    }

    public static VoiceMessageScreenModel.Resolution lastResolutionForTest() {
        return VoiceMessageScreenModel.resolveDetailed(currentSignalsForScreen(currentWidth(), currentHeight()));
    }

    public static Overlay overlayForTest() {
        return overlayState.overlay();
    }

    public static boolean hasHeldForTest() {
        return heldClip != null;
    }

    public static boolean hasParkedHeldForTest() {
        return hasParkedHeldInternal();
    }

    public static boolean heldUnknownForTest() {
        return heldUnknown;
    }

    public static String localNoticeForTest() {
        return localNotice;
    }

    public static boolean productionCandidateSeenForTest() {
        return productionCandidateSeen;
    }

    public static DraftSnapshot entrySnapshotForTest() {
        return entrySnapshot;
    }

    public static boolean returnTokenPendingForTest() {
        return returnToken != null;
    }

    public static boolean isTerminatedForTest() {
        return terminated;
    }

    /** Last layout computed by the active voice screen, or {@code null} when no screen is open. */
    public static dev.fugu.companion.client.voice.VoiceMessageScreenLayout.Result lastLayoutForTest() {
        VoiceMessageScreen screen = activeVoiceScreen;
        return screen == null ? null : screen.lastLayoutForTest();
    }

    // Legacy test hooks for clientBot (kept for compile compatibility) ---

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

    // --- Production ports ---------------------------------------------------------

    private static final class ProductionRecorderPort implements VoiceMessagePorts.VoiceRecorderPort {
        @Override
        public void startAsync(VoiceMessagePorts.StartCallback callback) {
            try {
                WORKER.execute(
                        () -> {
                            boolean ok = true;
                            Throwable failure = null;
                            try {
                                RECORDER.start();
                            } catch (Throwable t) {
                                ok = false;
                                failure = t;
                            }
                            boolean okFinal = ok;
                            Throwable failureFinal = failure;
                            try {
                                Minecraft.getInstance().execute(() -> callback.onStartResult(okFinal, failureFinal));
                            } catch (Throwable ignored) {
                                // Client gone: generation guard / next discard stops capture.
                            }
                        });
            } catch (RuntimeException ex) {
                callback.onStartResult(false, ex);
            }
        }

        @Override
        public void stopAndEncodeAsync(VoiceMessagePorts.EncodeCallback callback) {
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
                            VoiceMessagePorts.EncodeResult encoded =
                                    new VoiceMessagePorts.EncodeResult(pcmCount, ogg, durationMs, waveform, failed);
                            try {
                                Minecraft.getInstance().execute(() -> callback.onEncodeResult(encoded));
                            } catch (Throwable ignored) {
                                // Client gone; generation was invalidated by the close path.
                            }
                        });
            } catch (RuntimeException ex) {
                callback.onEncodeResult(new VoiceMessagePorts.EncodeResult(0, null, 0, null, true));
            }
        }

        @Override
        public void discardUpTo(long generation) {
            queueRecorderDiscardUpTo(generation);
        }

        @Override
        public void discard() {
            queueRecorderDiscard();
        }
    }

    private static final class ProductionPlaybackPort implements VoiceMessagePorts.VoicePlaybackPort {
        @Override
        public boolean playPreview(byte[] ogg, int durationMs) {
            Minecraft client = Minecraft.getInstance();
            return client != null && VoicePlaybackService.playPreview(client, ogg, durationMs);
        }

        @Override
        public void stopPreview() {
            VoicePlaybackService.stopPreview();
        }

        @Override
        public boolean isPreviewPlaying() {
            return VoicePlaybackService.isPreviewPlayingForTest();
        }
    }

    /**
     * Production send port: the pre-existing MediaGateway flow only (per
     * candidate token 3s+20s, upload 3s+20s; candidates fixed at acceptance).
     * No new external query and no real publish beyond the existing
     * {@code media voice <assetId>} command. {@link #query} may identify a
     * complete-match candidate row, but the adapter gates it to UNKNOWN.
     */
    private static final class ProductionSendPort implements VoiceMessagePorts.VoiceSendPort {
        private record Candidate(String gateway, String grant) {}

        private volatile List<Candidate> preparedCandidates;
        private volatile MediaUploadClient currentApi;
        private volatile Thread currentThread;

        @Override
        public boolean production() {
            return true;
        }

        @Override
        public VoiceMessagePorts.SendPlan prepare() {
            List<String> gateways =
                    MediaGatewaySetting.uploadOrder(
                            MediaGatewayState.serverGateway(),
                            null,
                            MediaGatewayState.localGateway(),
                            MediaGatewayState.localServer());
            List<Candidate> candidates = new ArrayList<>(gateways.size());
            for (String gateway : gateways) {
                String grant =
                        sameGateway(gateway, MediaGatewayState.serverGateway())
                                        || (MediaGatewayState.localServer()
                                                && sameGateway(gateway, MediaGatewayState.localGateway()))
                                ? MediaGatewayState.serverGrant()
                                : "";
                candidates.add(new Candidate(gateway, grant == null ? "" : grant));
            }
            preparedCandidates = candidates;
            return new VoiceMessagePorts.SendPlan(candidates.size());
        }

        @Override
        public void upload(
                VoiceMessagePorts.SendPlan plan,
                long operationId,
                byte[] payload,
                String subject,
                BooleanSupplier cancelled,
                VoiceMessagePorts.UploadCallback callback) {
            List<Candidate> candidates =
                    preparedCandidates == null ? List.of() : preparedCandidates;
            preparedCandidates = null;
            Thread thread =
                    new Thread(
                            () -> {
                                SendOutcome outcome = null;
                                String assetId = null;
                                String detail = null;
                                Throwable error = null;
                                boolean tokenEmpty = false;
                                try {
                                    for (Candidate candidate : candidates) {
                                        if (cancelled.getAsBoolean()
                                                || Thread.currentThread().isInterrupted()) {
                                            outcome = SendOutcome.UPLOAD_IO_ERROR;
                                            break;
                                        }
                                        MediaUploadClient api = null;
                                        try {
                                            api = new MediaUploadClient(candidate.gateway(), 3000, 20_000);
                                            currentApi = api;
                                            sendClient = api;
                                            Optional<String> minted =
                                                    api.issueToken(subject, candidate.grant(), cancelled);
                                            String token = minted.orElse(null);
                                            if (token == null || token.isBlank()) {
                                                tokenEmpty = true;
                                                continue;
                                            }
                                            if (cancelled.getAsBoolean()
                                                    || Thread.currentThread().isInterrupted()) {
                                                outcome = SendOutcome.UPLOAD_IO_ERROR;
                                                break;
                                            }
                                            MediaUploadClient.UploadResult result =
                                                    api.uploadBytes(token, payload, "audio/ogg", cancelled);
                                            if (result.ok()
                                                    && result.assetId() != null
                                                    && !result.assetId().isBlank()) {
                                                assetId = result.assetId();
                                                outcome = SendOutcome.UPLOADED;
                                            } else if (result.ok()) {
                                                outcome = SendOutcome.UPLOAD_OK_EMPTY_ID;
                                                detail = VoiceMessages.sendFailure(result.code());
                                            } else {
                                                outcome = SendOutcome.UPLOAD_REJECTED;
                                                detail = VoiceMessages.sendFailure(result.code());
                                            }
                                            break;
                                        } catch (Throwable ex) {
                                            if (cancelled.getAsBoolean()
                                                    || Thread.currentThread().isInterrupted()) {
                                                outcome = SendOutcome.UPLOAD_IO_ERROR;
                                                break;
                                            }
                                            // IO failure on this candidate: fall through to the next gateway.
                                            error = ex;
                                        } finally {
                                            if (currentApi == api) {
                                                currentApi = null;
                                            }
                                            if (sendClient == api) {
                                                sendClient = null;
                                            }
                                        }
                                    }
                                    if (outcome == null) {
                                        outcome =
                                                error != null
                                                        ? SendOutcome.UPLOAD_IO_ERROR
                                                        : tokenEmpty
                                                                ? SendOutcome.TOKEN_EMPTY
                                                                : SendOutcome.NO_CANDIDATE;
                                        if (error != null) {
                                            detail = UploadMessages.ioFailure(error);
                                        }
                                    }
                                } catch (Throwable t) {
                                    if (outcome == null) {
                                        outcome = SendOutcome.UPLOAD_IO_ERROR;
                                    }
                                    if (detail == null) {
                                        detail = UploadMessages.ioFailure(t);
                                    }
                                }
                                VoiceMessagePorts.UploadFinished finished =
                                        new VoiceMessagePorts.UploadFinished(outcome, assetId, detail);
                                try {
                                    Minecraft.getInstance().execute(() -> callback.onFinished(finished));
                                } catch (Throwable ignored) {
                                    // Client gone; generation was already invalidated by the close path.
                                }
                            },
                            "fugu-voice-upload");
            currentThread = thread;
            sendThread = thread;
            thread.setDaemon(true);
            thread.start();
        }

        @Override
        public VoiceMessagePorts.AnchorCapture captureAnchor() {
            return chatHeadMessageStrict(Minecraft.getInstance());
        }

        @Override
        public void invokePublishCommand(String assetId) {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.getConnection() == null) {
                throw new IllegalStateException("not connected");
            }
            client.getConnection().sendCommand("media voice " + assetId);
        }

        @Override
        public QueryResult query(long operationId, String assetId) {
            if (assetId == null || assetId.isBlank()) {
                return QueryResult.UNKNOWN;
            }
            Minecraft client = Minecraft.getInstance();
            VoiceMessages.ConfirmResult scan = scanChatForConfirmation(client, assetId);
            // Candidate identification only: the adapter gates this to UNKNOWN in production.
            return scan.confirmed() ? QueryResult.SENT : QueryResult.UNKNOWN;
        }

        @Override
        public void cancelUpload() {
            MediaUploadClient api = currentApi;
            if (api != null) {
                api.cancel();
            }
            Thread thread = currentThread;
            if (thread != null) {
                thread.interrupt();
            }
        }
    }
}
