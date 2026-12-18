package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.client.voice.ChatVoiceUi;
import dev.fugu.companion.fabric.client.voice.VoicePlaybackService;
import dev.fugu.companion.fabric.media.VoicePlaybackModel;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import dev.fugu.companion.fabric.media.VoiceUiLayout.Geometry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Real-client OpenGL scenario for B-261 chat voice messages: opens chat,
 * clicks the voice button (deterministic test tone, no microphone), records
 * ~2s, stops to preview, plays the preview locally, sends (gateway upload
 * when available), waits for the server {@code [ボイス]} line, plays it back
 * via {@code media voice show}, and stops via the client-local stop line.
 * When the gateway is absent the send fails but the preview is retained and
 * the UI steps still pass; metrics in report.json say which path ran. Playback
 * is started and stopped by clicking the actual chat components through
 * {@code ChatScreen.handleComponentClicked} (no direct sendCommand bypass).
 * With {@code fugu.voice.requireGateway=true} (real-client-test.ps1) the
 * upload, voice line, playback and stop-by-click are all mandatory for PASS.
 */
public final class ChatVoiceUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 300_000L;

    private enum Phase {
        WAIT_JOIN,
        OPEN_CHAT,
        SHOT_IDLE,
        CLICK_RECORD,
        WAIT_RECORDING,
        HOLD_RECORDING,
        CLICK_STOP,
        WAIT_PREVIEW,
        SHOT_PREVIEW,
        CLICK_PREVIEW_PLAY,
        WAIT_PREVIEW_PLAYING,
        CLICK_PREVIEW_STOP,
        WAIT_PREVIEW_STOPPED,
        CLICK_SEND,
        WAIT_SEND,
        SHOT_AFTER_SEND,
        WAIT_VOICE_LINE,
        SHOT_VOICE_LINE,
        CLICK_PLAY_LINE,
        WAIT_PLAYING,
        SHOT_PLAYING,
        CLICK_STOP_PLAYBACK,
        WAIT_STOPPED,
        SHOT_STOPPED,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private long recordingStartMs;
    private long sendStartMs;
    private long lineWaitStartMs;
    private long playStartMs;
    private int previewDurationMs;
    private int previewPcmCount;
    private int previewOggBytes;
    private boolean uploadOk;
    private String sentAssetId = "";
    private String sendError = "";
    private boolean voiceLineFound;
    private String voiceLineAssetId = "";
    private boolean previewPlaySeen;
    private boolean playbackSeen;
    private boolean playbackStopped;
    private boolean playbackStoppedByClick;
    private boolean stopClickedWhilePlaying;
    private boolean sendConfirmed;
    private String playbackDetail = "";
    private int fuguErrors;
    private final boolean gatewayRequired;

    public ChatVoiceUiBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        // Strict gate (L5a): -Dfugu.voice.requireGateway=true (or env fallback used by
        // real-client-test.ps1's gradle path) demands a real gateway upload + [ボイス]
        // line + playback. Standalone runs stay UI-only.
        this.gatewayRequired = parseGatewayRequired();
        // Deterministic tone instead of a microphone (explicit opt-in only). A launch
        // -D value wins; otherwise env, otherwise the default tone.
        if (System.getProperty("fugu.voice.testSource") == null) {
            String envTone = System.getenv("FUGU_VOICE_TEST_SOURCE");
            System.setProperty(
                    "fugu.voice.testSource", envTone != null && !envTone.isBlank() ? envTone.trim() : "tone");
        }
    }

    private static boolean parseGatewayRequired() {
        Boolean fromProperty = parseBooleanOrNull(System.getProperty("fugu.voice.requireGateway"));
        if (fromProperty != null) {
            return fromProperty;
        }
        Boolean fromEnv = parseBooleanOrNull(System.getenv("FUGU_VOICE_REQUIRE_GATEWAY"));
        return fromEnv != null && fromEnv;
    }

    private static Boolean parseBooleanOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String v = raw.trim();
        if (v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes")) {
            return Boolean.TRUE;
        }
        if (v.equalsIgnoreCase("false") || v.equals("0") || v.equalsIgnoreCase("no") || v.equalsIgnoreCase("off")) {
            return Boolean.FALSE;
        }
        return null;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownClient(client);
            } else {
                failFlushTicks--;
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"chat-voice-ui".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            fuguErrors++;
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        fuguErrors++;
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case OPEN_CHAT -> tickOpenChat(client);
            case SHOT_IDLE -> tickShotIdle(client, now);
            case CLICK_RECORD -> tickClickRecord(client);
            case WAIT_RECORDING -> tickWaitRecording(client, now);
            case HOLD_RECORDING -> tickHoldRecording(client, now);
            case CLICK_STOP -> tickClickStop(client);
            case WAIT_PREVIEW -> tickWaitPreview(client, now);
            case SHOT_PREVIEW -> tickShotPreview(client, now);
            case CLICK_PREVIEW_PLAY -> tickClickPreviewPlay(client);
            case WAIT_PREVIEW_PLAYING -> tickWaitPreviewPlaying(client, now);
            case CLICK_PREVIEW_STOP -> tickClickPreviewStop(client);
            case WAIT_PREVIEW_STOPPED -> tickWaitPreviewStopped(client, now);
            case CLICK_SEND -> tickClickSend(client, now);
            case WAIT_SEND -> tickWaitSend(client, now);
            case SHOT_AFTER_SEND -> tickShotAfterSend(client, now);
            case WAIT_VOICE_LINE -> tickWaitVoiceLine(client, now);
            case SHOT_VOICE_LINE -> tickShotVoiceLine(client, now);
            case CLICK_PLAY_LINE -> tickClickPlayLine(client, now);
            case WAIT_PLAYING -> tickWaitPlaying(client, now);
            case SHOT_PLAYING -> tickShotPlaying(client, now);
            case CLICK_STOP_PLAYBACK -> tickClickStopPlayback(client);
            case WAIT_STOPPED -> tickWaitStopped(client, now);
            case SHOT_STOPPED -> tickShotStopped(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 400) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_CHAT;
    }

    private void tickOpenChat(Minecraft client) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOT_IDLE;
    }

    private void tickShotIdle(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "01-chat-voice-button.png");
        recordPass("chat_open_voice_button", "screenshot=01-chat-voice-button.png", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLICK_RECORD;
    }

    private void tickClickRecord(Minecraft client) {
        Geometry geom = currentGeometry(client, false);
        if (geom.button().width() <= 0) {
            throw new IllegalStateException("Voice button is hidden at this screen width");
        }
        clickCenter(client, centerX(geom.button()), centerY(geom.button()));
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_RECORDING;
    }

    private void tickWaitRecording(Minecraft client, long now) {
        if (!ChatVoiceUi.isRecordingForTest()) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "Voice recording did not start (sendError=" + ChatVoiceUi.lastSendErrorForTest() + ")");
            }
            return;
        }
        recordingStartMs = now;
        captureScreenshot(client, "02-recording.png");
        recordPass("recording_started", "testSource=tone", now);
        subTicks = 0;
        tickWait = 1;
        phase = Phase.HOLD_RECORDING;
    }

    private void tickHoldRecording(Minecraft client, long now) {
        if (now - recordingStartMs < 3500L) {
            return;
        }
        subTicks = 0;
        tickWait = 1;
        phase = Phase.CLICK_STOP;
    }

    private void tickClickStop(Minecraft client) {
        Geometry geom = currentGeometry(client, false);
        clickCenter(client, centerX(geom.stop()), centerY(geom.stop()));
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_PREVIEW;
    }

    private void tickWaitPreview(Minecraft client, long now) {
        // Session flips to PREVIEW immediately at stop; the Ogg encode itself
        // runs on the UI worker, so wait until the encoded bytes are applied.
        if (ChatVoiceUi.previewOggBytesForTest() <= 0) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Preview encode did not finish after recording stop (preview="
                                + ChatVoiceUi.isPreviewForTest()
                                + ")");
            }
            return;
        }
        if (!ChatVoiceUi.isPreviewForTest()) {
            throw new IllegalStateException("Preview disappeared after encode");
        }
        previewDurationMs = ChatVoiceUi.previewDurationMsForTest();
        previewPcmCount = ChatVoiceUi.previewPcmCountForTest();
        previewOggBytes = ChatVoiceUi.previewOggBytesForTest();
        if (previewDurationMs < 1200 || previewOggBytes <= 0) {
            throw new IllegalStateException(
                    "Preview audio too short/empty: durationMs="
                            + previewDurationMs
                            + " oggBytes="
                            + previewOggBytes
                            + " pcmCount="
                            + previewPcmCount);
        }
        recordPass(
                "recording_to_preview",
                "durationMs=" + previewDurationMs + " oggBytes=" + previewOggBytes + " pcmCount=" + previewPcmCount,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOT_PREVIEW;
    }

    private void tickShotPreview(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "03-preview.png");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLICK_PREVIEW_PLAY;
    }

    private void tickClickPreviewPlay(Minecraft client) {
        Geometry geom = currentGeometry(client, true);
        clickCenter(client, centerX(geom.play()), centerY(geom.play()));
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_PREVIEW_PLAYING;
    }

    private void tickWaitPreviewPlaying(Minecraft client, long now) {
        if (VoicePlaybackService.isPreviewPlayingForTest()) {
            previewPlaySeen = true;
            captureScreenshot(client, "04-preview-playing.png");
            recordPass("preview_playing", "durationMs=" + VoicePlaybackService.durationMsForTest(), now);
            subTicks = 0;
            tickWait = 2;
            phase = Phase.CLICK_PREVIEW_STOP;
            return;
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "Preview playback did not start (lastError=" + VoicePlaybackService.lastErrorForTest() + ")");
        }
    }

    private void tickClickPreviewStop(Minecraft client) {
        if (VoicePlaybackService.isPreviewPlayingForTest()) {
            Geometry geom = currentGeometry(client, true);
            clickCenter(client, centerX(geom.play()), centerY(geom.play()));
        }
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_PREVIEW_STOPPED;
    }

    private void tickWaitPreviewStopped(Minecraft client, long now) {
        if (VoicePlaybackService.isPreviewPlayingForTest() || VoicePlaybackService.isLoadingForTest()) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("Preview playback did not stop");
            }
            return;
        }
        recordPass("preview_stopped", "previewPlaySeen=" + previewPlaySeen, now);
        subTicks = 0;
        tickWait = 1;
        phase = Phase.CLICK_SEND;
    }

    private void tickClickSend(Minecraft client, long now) {
        Geometry geom = currentGeometry(client, true);
        sendStartMs = now;
        clickCenter(client, centerX(geom.send()), centerY(geom.send()));
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_SEND;
    }

    private void tickWaitSend(Minecraft client, long now) {
        if (ChatVoiceUi.isSendingForTest()) {
            if (now - sendStartMs > 90_000L) {
                throw new IllegalStateException("Voice upload did not settle within 90s");
            }
            return;
        }
        sendConfirmed = ChatVoiceUi.isSendConfirmedForTest();
        String sent = ChatVoiceUi.lastSentAssetIdForTest();
        if (sent != null && !sent.isBlank()) {
            uploadOk = true;
            sentAssetId = sent;
            recordPass("voice_upload_ok", "assetId=" + sent, now);
        } else {
            uploadOk = false;
            sendError = ChatVoiceUi.lastSendErrorForTest() == null ? "" : ChatVoiceUi.lastSendErrorForTest();
            if (!ChatVoiceUi.isPreviewForTest()) {
                throw new IllegalStateException("Upload failed and preview was not retained: " + sendError);
            }
            // Gateway absent/unreachable: UI flow still passes with the preview retained.
            stepResults.add(
                    new StepResult(
                            "voice_upload_unavailable_preview_retained",
                            "PASS",
                            "error=" + sendError + " (gateway absent path)",
                            Math.max(0L, now - stepStartMs)));
            stepStartMs = now;
        }
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOT_AFTER_SEND;
    }

    private void tickShotAfterSend(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "05-after-send.png");
        subTicks = 0;
        tickWait = 1;
        if (uploadOk) {
            lineWaitStartMs = now;
            phase = Phase.WAIT_VOICE_LINE;
        } else {
            phase = Phase.FINISH;
        }
    }

    private void tickWaitVoiceLine(Minecraft client, long now) {
        String assetId = findVoiceLineAssetId(client);
        if (assetId == null) {
            if (now - lineWaitStartMs > 30_000L) {
                throw new IllegalStateException(
                        "Uploaded OK (assetId=" + sentAssetId + ") but no [ボイス] chat line within 30s");
            }
            return;
        }
        voiceLineFound = true;
        voiceLineAssetId = assetId;
        recordPass("voice_chat_line", "assetId=" + assetId, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOT_VOICE_LINE;
    }

    private void tickShotVoiceLine(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "06-voice-line.png");
        subTicks = 0;
        tickWait = 1;
        phase = Phase.CLICK_PLAY_LINE;
    }

    private void tickClickPlayLine(Minecraft client, long now) {
        // Real click path: take the actual [ボイス] component's Style from the
        // chat history and run it through ChatScreen's own component-click
        // handler (the same route a mouse click takes), never a direct
        // sendCommand bypass.
        if (!(client.gui.screen() instanceof ChatScreen chatScreen)) {
            throw new IllegalStateException("Chat screen is not open to click the [ボイス] line");
        }
        Style style = findChatLineStyle(client, "[ボイス]", "media voice show " + voiceLineAssetId);
        if (style == null) {
            throw new IllegalStateException(
                    "No clickable [ボイス] component for assetId=" + voiceLineAssetId);
        }
        clickComponentStyle(chatScreen, style);
        playStartMs = now;
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_PLAYING;
    }

    private void tickWaitPlaying(Minecraft client, long now) {
        if (VoicePlaybackService.isRemotePlayingForTest()) {
            playbackSeen = true;
            subTicks = 0;
            tickWait = 1;
            phase = Phase.SHOT_PLAYING;
            return;
        }
        String err = VoicePlaybackService.lastErrorForTest();
        if ((VoicePlaybackService.isLoadingForTest() == false) && err != null && !err.isEmpty()) {
            throw new IllegalStateException("Voice playback failed: " + err);
        }
        if (now - playStartMs > 40_000L) {
            throw new IllegalStateException(
                    "Voice playback did not start within 40s (lastError=" + err + ")");
        }
    }

    private void tickShotPlaying(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "07-playing.png");
        subTicks = 0;
        tickWait = 1;
        phase = Phase.CLICK_STOP_PLAYBACK;
    }

    private void tickClickStopPlayback(Minecraft client) {
        // Required evidence: while playback is still running, click the actual
        // "[■ 停止]" component from the playing line through ChatScreen's own
        // handler. Natural completion before the click is a scenario failure.
        if (!VoicePlaybackService.isPlayingForTest()) {
            throw new IllegalStateException("Playback finished before the stop line could be clicked");
        }
        if (!(client.gui.screen() instanceof ChatScreen chatScreen)) {
            throw new IllegalStateException("Chat screen is not open to click the stop line");
        }
        Style stopStyle = findChatLineStyle(client, "ボイスメッセージ再生中", VoicePlaybackModel.STOP_COMMAND);
        if (stopStyle == null) {
            throw new IllegalStateException("No clickable stop component in the playing line");
        }
        stopClickedWhilePlaying = true;
        playbackDetail = "stop-click-actual-line";
        clickComponentStyle(chatScreen, stopStyle);
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_STOPPED;
    }

    private void tickWaitStopped(Minecraft client, long now) {
        if (VoicePlaybackService.isPlayingForTest() || VoicePlaybackService.isLoadingForTest()) {
            subTicks++;
            if (subTicks > 100) {
                throw new IllegalStateException("Voice playback did not stop after stop click");
            }
            return;
        }
        playbackStopped = true;
        playbackStoppedByClick = stopClickedWhilePlaying;
        recordPass(
                "voice_playback_stopped",
                "detail=" + playbackDetail + " playbackStoppedByClick=" + playbackStoppedByClick,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SHOT_STOPPED;
    }

    private void tickShotStopped(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "08-stopped.png");
        recordPass("stopped_screenshot", "screenshot=08-stopped.png", now);
        tickWait = 1;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        // Refresh before closing the screen (close discards UI state): a late
        // confirmation after the normal window may have settled by now.
        sendConfirmed = sendConfirmed || ChatVoiceUi.isSendConfirmedForTest();
        boolean previewGoneAfterSend = !ChatVoiceUi.isPreviewForTest();
        boolean gatewayPathOk = voiceLineFound && playbackSeen && playbackStoppedByClick;
        // Strict gate: the client's own confirmation watch must have matched
        // our [ボイス] line and returned to IDLE (preview gone). If the scan
        // misses the line, this FAILs instead of passing on upload alone.
        boolean strictGatewayOk =
                uploadOk && gatewayPathOk && sendConfirmed && previewGoneAfterSend;
        boolean pass =
                previewDurationMs >= 1200
                        && previewPlaySeen
                        && (gatewayRequired ? strictGatewayOk : (!uploadOk || gatewayPathOk));
        String error = null;
        if (!pass) {
            error =
                    gatewayRequired && !uploadOk
                            ? "gateway required but upload did not succeed (see metrics)"
                            : gatewayRequired && uploadOk && (!sendConfirmed || !previewGoneAfterSend)
                                    ? "gateway required but client send-confirmation did not settle (see metrics)"
                                    : "UI flow incomplete (see metrics)";
        }
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        shutdownClient(client);
    }

    // --- Helpers ---

    private Geometry currentGeometry(Minecraft client, boolean preview) {
        Screen screen = client.gui.screen();
        int width = screen == null ? 854 : screen.width;
        int height = screen == null ? 480 : screen.height;
        return VoiceUiLayout.geometry(width, height, preview);
    }

    private static int centerX(dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect rect) {
        return rect.x() + rect.width() / 2;
    }

    private static int centerY(dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect rect) {
        return rect.y() + rect.height() / 2;
    }

    private static void clickCenter(Minecraft client, int x, int y) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof ChatScreen)) {
            throw new IllegalStateException("Chat screen is not open for click at " + x + "," + y);
        }
        screen.mouseClicked(new MouseButtonEvent(x, y, new MouseButtonInfo(0, 0)), false);
    }

    /**
     * Invokes ChatScreen's private component-click handler so the real
     * ChatScreenMixin interception runs (clientBot harness only). Reflection
     * failure is a hard scenario failure: no direct-command fallback may
     * bypass the mixin path being verified.
     */
    private static void clickComponentStyle(ChatScreen chatScreen, Style style) {
        try {
            java.lang.reflect.Method method =
                    ChatScreen.class.getDeclaredMethod("handleComponentClicked", Style.class, boolean.class);
            method.setAccessible(true);
            method.invoke(chatScreen, style, false);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("ChatScreen.handleComponentClicked invocation failed", e);
        }
    }

    /**
     * Finds the newest chat component whose plain text contains {@code mustContain}
     * and whose click style runs exactly {@code commandEquals}; returns that
     * component's Style (the same Style a real mouse click would resolve).
     */
    private static Style findChatLineStyle(Minecraft client, String mustContain, String commandEquals) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return null;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            GuiMessage message = messages.get(i);
            if (message == null || message.content() == null) {
                continue;
            }
            Component content = message.content();
            if (!content.getString().contains(mustContain)) {
                continue;
            }
            Style style = findStyleWithCommand(content, commandEquals, 0);
            if (style != null) {
                return style;
            }
        }
        return null;
    }

    private static Style findStyleWithCommand(Component component, String command, int depth) {
        if (component == null || depth > 8) {
            return null;
        }
        Style style = component.getStyle();
        ClickEvent event = style.getClickEvent();
        if (event instanceof ClickEvent.RunCommand run && command.equals(run.command())) {
            return style;
        }
        List<Component> siblings = component.getSiblings();
        if (siblings != null) {
            for (Component sibling : siblings) {
                Style nested = findStyleWithCommand(sibling, command, depth + 1);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    private static String findVoiceLineAssetId(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return null;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            GuiMessage message = messages.get(i);
            if (message == null || message.content() == null) {
                continue;
            }
            Component content = message.content();
            if (!content.getString().contains("[ボイス]")) {
                continue;
            }
            String command = findRunCommand(content, 0);
            if (command != null && command.startsWith("media voice show ")) {
                String id = command.substring("media voice show ".length()).trim().split("\\s+")[0];
                return id.isEmpty() ? null : id;
            }
        }
        return null;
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        VoicePlaybackService.onDisconnect(client);
        ChatVoiceUi.onDisconnect();
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client);
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"fuguErrors\": ").append(fuguErrors).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"previewDurationMs\": ").append(previewDurationMs).append(",\n");
        sb.append("    \"previewPcmCount\": ").append(previewPcmCount).append(",\n");
        sb.append("    \"previewOggBytes\": ").append(previewOggBytes).append(",\n");
        sb.append("    \"previewPlaySeen\": ").append(previewPlaySeen).append(",\n");
        sb.append("    \"uploadOk\": ").append(uploadOk).append(",\n");
        sb.append("    \"sentAssetId\": \"").append(escapeJson(sentAssetId)).append("\",\n");
        sb.append("    \"sendError\": \"").append(escapeJson(sendError)).append("\",\n");
        sb.append("    \"voiceLineFound\": ").append(voiceLineFound).append(",\n");
        sb.append("    \"voiceLineAssetId\": \"").append(escapeJson(voiceLineAssetId)).append("\",\n");
        sb.append("    \"playbackSeen\": ").append(playbackSeen).append(",\n");
        sb.append("    \"playbackStopped\": ").append(playbackStopped).append(",\n");
        sb.append("    \"playbackStoppedByClick\": ").append(playbackStoppedByClick).append(",\n");
        sb.append("    \"sendConfirmed\": ").append(sendConfirmed).append(",\n");
        sb.append("    \"playbackDetail\": \"").append(escapeJson(playbackDetail)).append("\",\n");
        sb.append("    \"gatewayRequired\": ").append(gatewayRequired).append(",\n");
        sb.append("    \"testTone\": true,\n");
        sb.append("    \"fuguErrors\": ").append(fuguErrors).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(step.name()))
                    .append("\", \"status\": \"")
                    .append(escapeJson(step.status()))
                    .append("\", \"detail\": \"")
                    .append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ")
                    .append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(shot.name()))
                    .append("\", \"path\": \"")
                    .append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ")
                    .append(shot.bytes())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        String json = sb.toString();
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("summary.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report & summary to {} (status={})", dir, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
                // fall through
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
