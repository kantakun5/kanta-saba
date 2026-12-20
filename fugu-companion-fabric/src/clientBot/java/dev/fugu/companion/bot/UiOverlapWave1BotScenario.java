package dev.fugu.companion.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.bridge.CompanionHudContracts;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.emoji.ChatOverlayAnchor;
import dev.fugu.companion.client.emoji.DiscordEmojiCatalog;
import dev.fugu.companion.client.emoji.DiscordEmojiClientState;
import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.client.emoji.EmojiResolution;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.media.MediaUploadClient;
import dev.fugu.companion.client.onboarding.OnboardingClientState;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.CloseReason;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Overlay;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.QueryResult;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.SendOutcome;
import dev.fugu.companion.fabric.client.ChatEmojiUi;
import dev.fugu.companion.fabric.client.ChatInputEnhancements;
import dev.fugu.companion.fabric.client.ChatMultilineText;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.PetStatusHudOverlay;
import dev.fugu.companion.fabric.client.map.MapNavHudOverlay;
import dev.fugu.companion.fabric.client.map.MinimapHudOverlay;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.client.mixin.ChatScreenAccessor;
import dev.fugu.companion.fabric.client.mixin.MultilineChatAccessor;
import dev.fugu.companion.fabric.client.onboarding.OnboardingClientController;
import dev.fugu.companion.fabric.client.onboarding.OnboardingSnapshotBridge;
import dev.fugu.companion.fabric.client.raid.RaidHudOverlay;
import dev.fugu.companion.fabric.client.voice.ChatVoiceUi;
import dev.fugu.companion.fabric.client.voice.VoiceMessagePorts;
import dev.fugu.companion.fabric.client.voice.VoiceMessageScreen;
import dev.fugu.companion.fabric.media.VoiceUiLayout;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-296 Wave 1 real-client scenario ({@code ui-overlap-wave1}): the dedicated voice-message
 * screen (dimension tour, render/hit/focus rects, fake-port state machine), the chat emoji
 * picker/autocomplete two-axis resolution, and the 15 live-HUD gate with the mandatory
 * representative seven actually drawn.
 *
 * <p>Ownership (addendum §14.4): this bot single-owns {@code outDir/report.json} and writes
 * screenshots under {@code outDir/screenshots/}. It never writes {@code summary.json}
 * (PS-owned). No absolute user paths, UUIDs, real asset ids, chat bodies or secrets are
 * written to the report; synthetic ids only.</p>
 *
 * <p>Voice verification uses fake ports installed through
 * {@code ChatVoiceUi.installTestPortsForTest(...)} only: no microphone, no real gateway
 * upload, no {@code /media voice} publish, no Discord/API. The production gate is probed
 * before the fakes are installed (production query results are gated to UNKNOWN).</p>
 */
public final class UiOverlapWave1BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    /** Bot hard timeout (540s): shorter than the PS 600s so a report always survives. */
    private static final long HARD_TIMEOUT_MS = 540_000L;
    private static final int MAX_WAIT_TICKS = 1200;

    private static final String DRAFT_TEXT = "B296DRAFT1\nB296DRAFT2";
    /** Fallback search query for EMOJI_BUTTONS when the catalog has no "image" match. */
    private static final String PICKER_QUERY_FALLBACK = "image";
    private static final int DRAFT_CURSOR = 16;
    private static final int DRAFT_HIGHLIGHT = 21;
    private static final String ASSET_1 = "asset-0000000000000001";
    private static final String ASSET_2 = "asset-0000000000000002";
    private static final String ASSET_3 = "asset-0000000000000003";
    private static final String ASSET_4 = "asset-0000000000000004";

    private enum Phase {
        WAIT_JOIN,
        PROD_GATE,
        DIM_OPEN,
        DIM_TOUR,
        FOCUS_TESTS,
        V_CANCEL_START,
        V_PREVIEW,
        V_PLAY,
        V_DISCARD_CANCEL,
        V_DISCARD,
        V_REOPEN2,
        V_SEND_UNKNOWN,
        V_RECHECK_UNKNOWN,
        V_HOLD_CLOSE,
        V_HELD_SESSION,
        V_HELD_DISCARD,
        V_SENT_RETURN,
        V_NOTSENT_RECHECK,
        V_SEND_FAILED,
        V_WATCHDOG,
        V_ENC_DEADLINE,
        V_EMPTY_ENCODE,
        V_SHRINK,
        V_TERMINATE,
        EMOJI_SETUP,
        EMOJI_TRACK,
        EMOJI_COMPLETE,
        EMOJI_VANILLA,
        EMOJI_BUTTONS,
        EMOJI_NOFIT_CLOSE,
        EMOJI_SCROLL,
        EMOJI_DONE,
        HUD_CYCLE,
        HUD_LONGOPEN,
        HUD_EXTRAS,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail) {}

    private record ScreenshotRecord(String name, String file, long bytes) {}

    private record DimensionCase(String label, int logicalW, int logicalH, int guiScale, boolean startMustWork) {}

    private static final List<DimensionCase> DIMENSION_TOUR =
            List.of(
                    new DimensionCase("319x240@1", 319, 240, 1, false),
                    new DimensionCase("320x239@1", 320, 239, 1, false),
                    new DimensionCase("320x240@1", 320, 240, 1, true),
                    new DimensionCase("321x241@1", 321, 241, 1, true),
                    new DimensionCase("542x360@2", 542, 360, 2, false),
                    new DimensionCase("640x360@2", 640, 360, 2, false));

    // --- Fake ports (test-only; production classes are never constructed here) ---

    private static final class FakeClock implements VoiceMessagePorts.ClockPort {
        private final AtomicLong now;

        FakeClock(long startMs) {
            this.now = new AtomicLong(startMs);
        }

        @Override
        public long nowMs() {
            return now.get();
        }

        void advance(long ms) {
            now.addAndGet(ms);
        }
    }

    private static final class FakeRecorder implements VoiceMessagePorts.VoiceRecorderPort {
        boolean holdStart;
        boolean holdEncode;
        boolean startOk = true;
        VoiceMessagePorts.EncodeResult encodeResult = okEncode();
        VoiceMessagePorts.StartCallback pendingStart;
        VoiceMessagePorts.EncodeCallback pendingEncode;
        int startCount;
        int stopCount;
        int discardUpToCount;
        int discardCount;

        static VoiceMessagePorts.EncodeResult okEncode() {
            byte[] ogg = new byte[400];
            for (int i = 0; i < ogg.length; i++) {
                ogg[i] = (byte) (i % 251);
            }
            byte[] wave = new byte[64];
            for (int i = 0; i < wave.length; i++) {
                wave[i] = (byte) (40 + (i * 3) % 180);
            }
            return new VoiceMessagePorts.EncodeResult(1600, ogg, 1000, wave, false);
        }

        @Override
        public void startAsync(VoiceMessagePorts.StartCallback callback) {
            startCount++;
            if (holdStart) {
                pendingStart = callback;
            } else {
                callback.onStartResult(startOk, startOk ? null : new RuntimeException("fake mic failure"));
            }
        }

        @Override
        public void stopAndEncodeAsync(VoiceMessagePorts.EncodeCallback callback) {
            stopCount++;
            if (holdEncode) {
                pendingEncode = callback;
            } else {
                callback.onEncodeResult(encodeResult);
            }
        }

        @Override
        public void discardUpTo(long generation) {
            discardUpToCount++;
        }

        @Override
        public void discard() {
            discardCount++;
        }

        void releaseStart(Minecraft client, boolean ok) {
            VoiceMessagePorts.StartCallback cb = pendingStart;
            pendingStart = null;
            if (cb != null) {
                client.execute(() -> cb.onStartResult(ok, ok ? null : new RuntimeException("fake late start failure")));
            }
        }

        void releaseEncode(Minecraft client) {
            VoiceMessagePorts.EncodeCallback cb = pendingEncode;
            pendingEncode = null;
            if (cb != null) {
                VoiceMessagePorts.EncodeResult result = encodeResult;
                client.execute(() -> cb.onEncodeResult(result));
            }
        }
    }

    private static final class FakePlayback implements VoiceMessagePorts.VoicePlaybackPort {
        boolean accept = true;
        boolean playing;
        int playCount;
        int stopCount;

        @Override
        public boolean playPreview(byte[] ogg, int durationMs) {
            playCount++;
            if (accept) {
                playing = true;
            }
            return accept;
        }

        @Override
        public void stopPreview() {
            stopCount++;
            playing = false;
        }

        @Override
        public boolean isPreviewPlaying() {
            return playing;
        }

        void naturalEnd() {
            playing = false;
        }
    }

    private static final class FakeSend implements VoiceMessagePorts.VoiceSendPort {
        int candidateCount = 1;
        boolean holdUpload = true;
        boolean anchorSuccess = true;
        boolean publishThrows;
        QueryResult queryResult = QueryResult.UNKNOWN;
        VoiceMessagePorts.UploadCallback pendingUpload;
        int prepareCount;
        int uploadCount;
        int captureAnchorCount;
        int publishInvokeCount;
        int cancelCount;
        int queryCount;
        boolean sawRecheckingDuringQuery;

        @Override
        public boolean production() {
            return false;
        }

        @Override
        public VoiceMessagePorts.SendPlan prepare() {
            prepareCount++;
            return new VoiceMessagePorts.SendPlan(candidateCount);
        }

        @Override
        public void upload(
                VoiceMessagePorts.SendPlan plan,
                long operationId,
                byte[] payload,
                String subject,
                BooleanSupplier cancelled,
                VoiceMessagePorts.UploadCallback callback) {
            uploadCount++;
            if (holdUpload) {
                pendingUpload = callback;
            } else {
                callback.onFinished(new VoiceMessagePorts.UploadFinished(SendOutcome.UPLOAD_IO_ERROR, null, "fake immediate"));
            }
        }

        @Override
        public VoiceMessagePorts.AnchorCapture captureAnchor() {
            captureAnchorCount++;
            return anchorSuccess
                    ? VoiceMessagePorts.AnchorCapture.ok(new Object())
                    : VoiceMessagePorts.AnchorCapture.failed();
        }

        @Override
        public void invokePublishCommand(String assetId) {
            publishInvokeCount++;
            if (publishThrows) {
                throw new RuntimeException("fake publish injection failure");
            }
        }

        @Override
        public QueryResult query(long operationId, String assetId) {
            queryCount++;
            try {
                if (ChatVoiceUi.currentStateForTest() == VoiceMessageScreenModel.State.SEND_RECHECKING) {
                    sawRecheckingDuringQuery = true;
                }
            } catch (Throwable ignored) {
                // Observation only; never fail the query path.
            }
            return queryResult;
        }

        @Override
        public void cancelUpload() {
            cancelCount++;
        }

        void releaseUpload(Minecraft client, SendOutcome outcome, String assetId) {
            VoiceMessagePorts.UploadCallback cb = pendingUpload;
            pendingUpload = null;
            if (cb != null) {
                VoiceMessagePorts.UploadFinished finished =
                        new VoiceMessagePorts.UploadFinished(outcome, assetId, "fake");
                client.execute(() -> cb.onFinished(finished));
            }
        }
    }

    // --- HUD bookkeeping ---

    private static final class HudRecord {
        final String id;
        final boolean required;
        boolean activated;
        String stateDetail = "";
        long allowedVisibleDelta = -1;
        long blockedDelta = -1;
        long allowedRestoredDelta = -1;
        long externalBlockedDelta = -1;
        final List<String> shots = new ArrayList<>();
        String naReason = "";
        boolean observed;

        HudRecord(String id, boolean required) {
            this.id = id;
            this.required = required;
        }
    }

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final String runId;
    private final long startedAtMs = System.currentTimeMillis();

    private Phase phase = Phase.WAIT_JOIN;
    private int tickWait;
    private int subTicks;
    private int subStep;
    private boolean finished;
    private int failFlushTicks = -1;
    private int fuguErrors;

    private final List<StepResult> steps = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final Map<String, Boolean> checks = new LinkedHashMap<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    // Environment / audit
    private String gameDirSlot = "unknown";
    private int initialPhysicalW = -1;
    private int initialPhysicalH = -1;
    private int initialGuiScale = -1;
    private JsonObject configJson = new JsonObject();
    private JsonObject moduleAuditJson = new JsonObject();
    private boolean moduleAuditPassed;
    private String candidateSource = "fallback";
    private boolean candidateManifestUsed;

    // Fake ports
    private final FakeClock fakeClock = new FakeClock(System.currentTimeMillis());
    private final FakeRecorder fakeRecorder = new FakeRecorder();
    private final FakePlayback fakePlayback = new FakePlayback();
    private final FakeSend fakeSend = new FakeSend();
    private boolean productionGateOk;
    private boolean productionGateDetailRecorded;
    private long publishAttemptsBeforeSends = -1;
    // PA13-01: counter values finalized in V_TERMINATE before clearTestPortsForTest().
    private boolean countersFinalized;
    private long savedPublishAttempts;
    private long savedFakeInvokes;
    private long savedCreatedCount;
    // PA13-03: production-gate probe results (direct production query call is not possible).
    private boolean prodGatePortSelected;
    private boolean prodGateModelUnknownForced;

    // Dimension tour
    private int dimIndex;
    private final JsonArray dimensionsJson = new JsonArray();

    // Voice observations
    private final JsonObject voiceJson = new JsonObject();

    // Emoji observations
    private final JsonObject emojiJson = new JsonObject();
    private boolean emojiCatalogAvailable;
    private String emojiFirstAlias = "";
    /** EMOJI_BUTTONS search query, selected against the live catalog at phase start. */
    private String pickerQuery = PICKER_QUERY_FALLBACK;

    // HUD observations
    private final Map<String, HudRecord> hudRecords = new LinkedHashMap<>();
    private final JsonObject hudJson = new JsonObject();
    private int hudIndex;
    private boolean hudLongOpenInjected;
    private long hudLongOpenStartMs;
    private boolean hudLongOpenOk;
    private String hudLongOpenDetail = "";
    private boolean f1Ok;
    private boolean f1BlockedSeen;
    private long f1BlockedBefore;
    private long f1AllowedBefore;
    private boolean studioBranchOk;

    public UiOverlapWave1BotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        String envRun = System.getenv("FUGU_BOT_RUN_ID");
        String propRun = System.getProperty("fugu.bot.runId");
        this.runId = envRun != null && !envRun.isBlank()
                ? envRun.trim()
                : propRun != null && !propRun.isBlank() ? propRun.trim() : "unknown";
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
            if (!"ui-overlap-wave1".equals(scenario)) {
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
            case PROD_GATE -> tickProdGate(client, now);
            case DIM_OPEN -> tickDimOpen(client, now);
            case DIM_TOUR -> tickDimTour(client, now);
            case FOCUS_TESTS -> tickFocusTests(client, now);
            case V_CANCEL_START -> tickCancelStart(client, now);
            case V_PREVIEW -> tickPreview(client, now);
            case V_PLAY -> tickPlay(client, now);
            case V_DISCARD_CANCEL -> tickDiscardCancel(client, now);
            case V_DISCARD -> tickDiscard(client, now);
            case V_REOPEN2 -> tickReopen2(client, now);
            case V_SEND_UNKNOWN -> tickSendUnknown(client, now);
            case V_RECHECK_UNKNOWN -> tickRecheckUnknown(client, now);
            case V_HOLD_CLOSE -> tickHoldClose(client, now);
            case V_HELD_SESSION -> tickHeldSession(client, now);
            case V_HELD_DISCARD -> tickHeldDiscard(client, now);
            case V_SENT_RETURN -> tickSentReturn(client, now);
            case V_NOTSENT_RECHECK -> tickNotSentRecheck(client, now);
            case V_SEND_FAILED -> tickSendFailed(client, now);
            case V_WATCHDOG -> tickWatchdog(client, now);
            case V_ENC_DEADLINE -> tickEncDeadline(client, now);
            case V_EMPTY_ENCODE -> tickEmptyEncode(client, now);
            case V_SHRINK -> tickShrink(client, now);
            case V_TERMINATE -> tickTerminate(client, now);
            case EMOJI_SETUP -> tickEmojiSetup(client, now);
            case EMOJI_TRACK -> tickEmojiTrack(client, now);
            case EMOJI_COMPLETE -> tickEmojiComplete(client, now);
            case EMOJI_VANILLA -> tickEmojiVanilla(client, now);
            case EMOJI_BUTTONS -> tickEmojiButtons(client, now);
            case EMOJI_NOFIT_CLOSE -> tickEmojiNoFitClose(client, now);
            case EMOJI_SCROLL -> tickEmojiScroll(client, now);
            case EMOJI_DONE -> tickEmojiDone(client, now);
            case HUD_CYCLE -> tickHudCycle(client, now);
            case HUD_LONGOPEN -> tickHudLongOpen(client, now);
            case HUD_EXTRAS -> tickHudExtras(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void enter(Phase next) {
        phase = next;
        subTicks = 0;
        subStep = 0;
    }

    // --- Join / production gate / fake installation ---------------------------

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > MAX_WAIT_TICKS) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        gameDirSlot = leafName(client);
        Window window = client.getWindow();
        if (window != null) {
            initialPhysicalW = window.getScreenWidth();
            initialPhysicalH = window.getScreenHeight();
            initialGuiScale = window.getGuiScale();
        }
        configJson = buildConfigJson(client);
        moduleAuditJson = buildModuleAudit(client);
        recordPass("join", "user=" + user + " slot=" + gameDirSlot, now);
        subTicks = 0;
        tickWait = 2;
        enter(Phase.PROD_GATE);
    }

    private void tickProdGate(Minecraft client, long now) {
        // Production gate probe BEFORE fakes: the production send port must be installed
        // and every production query result must gate to UNKNOWN (candidate row or not).
        boolean prod = false;
        boolean gatedUnknown = false;
        try {
            prod = ChatVoiceUi.isProductionSendPortForTest();
            QueryResult gated =
                    VoiceMessageScreenModel.gateQueryResult(QueryResult.SENT, prod);
            gatedUnknown = gated == QueryResult.UNKNOWN
                    && VoiceMessageScreenModel.gateQueryResult(QueryResult.NOT_SENT, prod) == QueryResult.UNKNOWN;
        } catch (Throwable t) {
            prod = false;
            gatedUnknown = false;
        }
        productionGateOk = prod && gatedUnknown;
        prodGatePortSelected = prod;
        prodGateModelUnknownForced = gatedUnknown;
        productionGateDetailRecorded = true;
        voiceJson.addProperty("productionPortBeforeFakes", prod);
        voiceJson.addProperty("productionQueryGatedUnknown", gatedUnknown);
        check("production_gate_unknown", productionGateOk,
                "production=" + prod + " gatedUnknown=" + gatedUnknown);

        MediaUploadClient.resetCreatedCountForTest();
        ChatVoiceUi.resetPublishAttemptsForTest();
        ChatVoiceUi.installTestPortsForTest(fakeRecorder, fakeSend, fakePlayback, fakeClock);
        boolean fakesInstalled = false;
        try {
            fakesInstalled = ChatVoiceUi.isTestPortsInstalledForTest()
                    && !ChatVoiceUi.isProductionSendPortForTest();
        } catch (Throwable ignored) {
            fakesInstalled = false;
        }
        check("fake_ports_installed", fakesInstalled, "testPortsInstalled=" + fakesInstalled);
        publishAttemptsBeforeSends = ChatVoiceUi.publishAttemptsForTest();
        check("publish_attempts_zero_before_sends", publishAttemptsBeforeSends == 0L,
                "publishAttempts=" + publishAttemptsBeforeSends);
        FuguHudGate.setProbeEnabledForTest(true);
        FuguHudGate.resetProbesForTest();
        recordPass("setup_fakes", "fake recorder/send/playback/clock installed; hud probes on", now);
        tickWait = 1;
        enter(Phase.DIM_OPEN);
    }

    // --- Dimension tour --------------------------------------------------------

    private void tickDimOpen(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof ChatScreen chat)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        setDraft(chat);
        tickWait = 2;
        subStep = 1;
        enterDimClick(client, chat, now);
    }

    private void enterDimClick(Minecraft client, ChatScreen chat, long now) {
        EmojiPickerLayout.Rect btn = VoiceUiLayout.voiceButtonRect(chat.width, chat.height);
        if (btn.width() <= 0 || btn.height() <= 0) {
            throw new IllegalStateException("Voice button is not visible at " + chat.width + "x" + chat.height);
        }
        boolean consumed = chat.mouseClicked(
                new MouseButtonEvent(btn.x() + btn.width() / 2.0, btn.y() + btn.height() / 2.0, new MouseButtonInfo(0, 0)),
                false);
        require(consumed, "voice button center click not consumed");
        tickWait = 2;
        // Verify on next tick that the dedicated screen opened without starting anything.
        phase = Phase.DIM_TOUR;
        subStep = 0;
        dimIndex = 0;
    }

    private void tickDimTour(Minecraft client, long now) {
        if (dimIndex >= DIMENSION_TOUR.size()) {
            // Tour complete; screen is at 640x360@2 in IDLE.
            recordPass("dimension_tour", "cases=" + DIMENSION_TOUR.size(), now);
            tickWait = 1;
            enter(Phase.FOCUS_TESTS);
            return;
        }
        if (subStep == 9) {
            // Chat-side step: case 8 confirmed the discard, which returned to ChatScreen.
            // Handle it before requiring the voice screen (which is not open right now).
            require(client.gui.screen() instanceof ChatScreen,
                    "expected chat after discard, got " + client.gui.screen());
            ChatScreen chat = (ChatScreen) client.gui.screen();
            openVoiceFromChat(client, chat);
            tickWait = 2;
            dimIndex++;
            subTicks = 0;
            subStep = 0;
            return;
        }
        VoiceMessageScreen voice = requireVoiceScreen(client);
        DimensionCase dim = DIMENSION_TOUR.get(dimIndex);
        Window window = client.getWindow();
        int physW = dim.logicalW() * dim.guiScale();
        int physH = dim.logicalH() * dim.guiScale();
        switch (subStep) {
            case 0 -> {
                // Apply + settle (bounded re-apply absorbs GLFW size-event latency).
                if (window != null) {
                    if (window.getGuiScale() != dim.guiScale()) {
                        window.setGuiScale(dim.guiScale());
                    }
                    if (window.getScreenWidth() != physW || window.getScreenHeight() != physH) {
                        window.setWindowed(physW, physH);
                    }
                }
                voice.resize(dim.logicalW(), dim.logicalH());
                tickWait = 1;
                subStep = 1;
            }
            case 1 -> {
                int measuredGuiW = window == null ? -1 : window.getGuiScaledWidth();
                int measuredGuiH = window == null ? -1 : window.getGuiScaledHeight();
                int measuredScale = window == null ? -1 : window.getGuiScale();
                int measuredPhysW = window == null ? -1 : window.getScreenWidth();
                int measuredPhysH = window == null ? -1 : window.getScreenHeight();
                boolean settled = measuredGuiW == dim.logicalW()
                        && measuredGuiH == dim.logicalH()
                        && measuredScale == dim.guiScale()
                        && measuredPhysW == physW
                        && measuredPhysH == physH
                        && voice.width == dim.logicalW()
                        && voice.height == dim.logicalH();
                if (!settled) {
                    if (subTicks < 60) {
                        subTicks++;
                        if (window != null) {
                            if (measuredScale != dim.guiScale()) {
                                window.setGuiScale(dim.guiScale());
                            }
                            if (measuredPhysW != physW || measuredPhysH != physH) {
                                window.setWindowed(physW, physH);
                            }
                        }
                        voice.resize(dim.logicalW(), dim.logicalH());
                        tickWait = 1;
                        return;
                    }
                    JsonObject entry = dimensionEntry(dim, measuredGuiW, measuredGuiH, measuredScale,
                            measuredPhysW, measuredPhysH, voice.width, voice.height, null);
                    dimensionsJson.add(entry);
                    check("dim_" + dim.label() + "_measured", false,
                            "requested logical=" + dim.logicalW() + "x" + dim.logicalH()
                                    + " measured=" + measuredGuiW + "x" + measuredGuiH
                                    + " scale=" + measuredScale + " phys=" + measuredPhysW + "x" + measuredPhysH
                                    + " screen=" + voice.width + "x" + voice.height);
                    dimIndex++;
                    subTicks = 0;
                    subStep = 0;
                    return;
                }
                subTicks = 0;
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                // Read the rendered layout at this real size and exercise the start button.
                VoiceMessageScreenLayout.Result layout = voice.lastLayoutForTest();
                require(layout != null, "no rendered layout at " + dim.label());
                boolean insufficient = layout.layoutInsufficient();
                boolean expectInsufficient = dim.logicalW() < 320 || dim.logicalH() < 240;
                check("dim_" + dim.label() + "_layoutflag", insufficient == expectInsufficient,
                        "layoutInsufficient=" + insufficient + " expected=" + expectInsufficient);
                Optional<VoiceMessageScreenLayout.PlacedElement> start = layout.element(VoiceMessageScreenLayout.Element.START_RECORDING);
                boolean startVisible = start.map(VoiceMessageScreenLayout.PlacedElement::visible).orElse(false);
                boolean startEnabled = start.map(VoiceMessageScreenLayout.PlacedElement::enabled).orElse(false);
                boolean startHit = start.map(VoiceMessageScreenLayout.PlacedElement::hitTestable).orElse(false);
                int startsBefore = fakeRecorder.startCount;
                // Capture the IDLE frame before any click changes the state/layout.
                if ("320x240@1".equals(dim.label()) || "640x360@2".equals(dim.label())) {
                    captureScreenshot(client, "voice-idle-" + dim.label().replace('@', '-') + ".png");
                }
                String attemptResult;
                if (dim.startMustWork()) {
                    check("dim_" + dim.label() + "_startable", startVisible && startEnabled && startHit,
                            "visible=" + startVisible + " enabled=" + startEnabled + " hittable=" + startHit);
                    checkRenderFocusEqual(voice, VoiceMessageScreenLayout.Element.START_RECORDING, "dim_" + dim.label());
                    clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                    tickWait = 2;
                    subStep = 3;
                    attemptResult = "clicked";
                } else if (expectInsufficient) {
                    //too small: a center click must not start recording
                    clickElementQuiet(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                    tickWait = 2;
                    subStep = 4;
                    attemptResult = "clicked-disabled";
                } else {
                    tickWait = 1;
                    subStep = 5;
                    attemptResult = "observed-enabled";
                }
                JsonObject entry = dimensionEntry(dim, layout.width(), layout.height(), dim.guiScale(),
                        dim.logicalW() * dim.guiScale(), dim.logicalH() * dim.guiScale(),
                        voice.width, voice.height, attemptResult);
                entry.addProperty("startVisible", startVisible);
                entry.addProperty("startEnabled", startEnabled);
                entry.addProperty("startHittable", startHit);
                entry.addProperty("layoutInsufficient", insufficient);
                dimensionsJson.add(entry);
            }
            case 3 -> {
                // startMustWork sizes: expect STARTING (fake holds the callback only when configured;
                // here holdStart is false unless a later phase set it, so RECORDING may already apply).
                boolean started = fakeRecorder.startCount > 0;
                VoiceMessageScreenModel.State state = currentVoiceState();
                check("dim_" + dim.label() + "_started", started
                                && (state == VoiceMessageScreenModel.State.STARTING
                                        || state == VoiceMessageScreenModel.State.RECORDING),
                        "state=" + state + " starts=" + fakeRecorder.startCount);
                checkHitEqualsCaptured(voice, VoiceMessageScreenLayout.Element.START_RECORDING, "dim_" + dim.label());
                // Cancel back to IDLE (Esc in STARTING cancels; in RECORDING Esc stops to ENCODING,
                // so use the cancel button only when STARTING, otherwise stop+discard via preview).
                if (state == VoiceMessageScreenModel.State.STARTING) {
                    voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                } else if (state == VoiceMessageScreenModel.State.RECORDING) {
                    // Stop via button -> ENCODING -> (fake immediate encode) PREVIEW; Esc then opens
                    // discard confirm; confirm returns to chat. Reopen voice for the next case.
                    clickElement(voice, VoiceMessageScreenLayout.Element.STOP_RECORDING);
                    tickWait = 2;
                    subStep = 6;
                    return;
                }
                tickWait = 2;
                subStep = 7;
            }
            case 4 -> {
                VoiceMessageScreenModel.State state = currentVoiceState();
                check("dim_" + dim.label() + "_rejected", state == VoiceMessageScreenModel.State.IDLE,
                        "state=" + state);
                // Outside click must not start anything either.
                int starts = fakeRecorder.startCount;
                voice.mouseClicked(new MouseButtonEvent(1, 1, new MouseButtonInfo(0, 0)), false);
                tickWait = 2;
                check("dim_" + dim.label() + "_outside_noop",
                        fakeRecorder.startCount == starts && currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "starts=" + fakeRecorder.startCount + " state=" + currentVoiceState());
                dimIndex++;
                subTicks = 0;
                subStep = 0;
            }
            case 5 -> {
                check("dim_" + dim.label() + "_enabled", startEnabledObserved(voice),
                        "startEnabledObserved=" + startEnabledObserved(voice));
                dimIndex++;
                subTicks = 0;
                subStep = 0;
            }
            case 6 -> {
                // RECORDING stop path: wait PREVIEW (fake encode immediate), discard-confirm, reopen.
                VoiceMessageScreenModel.State state = currentVoiceState();
                if (state == VoiceMessageScreenModel.State.ENCODING || state == VoiceMessageScreenModel.State.RECORDING) {
                    if (++subTicks > MAX_WAIT_TICKS) {
                        throw new IllegalStateException("stop-to-preview timed out at " + dim.label());
                    }
                    return;
                }
                require(state == VoiceMessageScreenModel.State.PREVIEW, "expected PREVIEW after stop, got " + state);
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                subStep = 8;
            }
            case 7 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "expected IDLE after STARTING cancel at " + dim.label() + ", got " + currentVoiceState());
                dimIndex++;
                subTicks = 0;
                subStep = 0;
            }
            case 8 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(voice, VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 2;
                subStep = 9;
            }
            // case 9 is handled at the method head (chat side; see above).
            default -> throw new IllegalStateException("bad dim subStep " + subStep);
        }
    }

    private boolean startEnabledObserved(VoiceMessageScreen voice) {
        VoiceMessageScreenLayout.Result layout = voice.lastLayoutForTest();
        return layout != null
                && layout.element(VoiceMessageScreenLayout.Element.START_RECORDING)
                        .map(VoiceMessageScreenLayout.PlacedElement::enabled)
                        .orElse(false);
    }

    private JsonObject dimensionEntry(DimensionCase dim, int measuredW, int measuredH, int scale,
                                      int physW, int physH, int screenW, int screenH, String attempt) {
        JsonObject o = new JsonObject();
        o.addProperty("label", dim.label());
        o.addProperty("requestedLogicalWidth", dim.logicalW());
        o.addProperty("requestedLogicalHeight", dim.logicalH());
        o.addProperty("measuredLogicalWidth", measuredW);
        o.addProperty("measuredLogicalHeight", measuredH);
        o.addProperty("guiScale", scale);
        o.addProperty("physicalWidth", physW);
        o.addProperty("physicalHeight", physH);
        o.addProperty("screenWidth", screenW);
        o.addProperty("screenHeight", screenH);
        if (attempt != null) {
            o.addProperty("startAttempt", attempt);
        }
        return o;
    }

    // --- Focus / keyboard at IDLE (640x360) -------------------------------------

    private void tickFocusTests(Minecraft client, long now) {
        if (subStep == 7) {
            // Chat-side step: case 6 confirmed the discard, which returned to ChatScreen.
            // Handle it before requiring the voice screen (which is not open right now).
            require(client.gui.screen() instanceof ChatScreen, "expected chat after discard");
            recordPass("focus_keyboard", "tab/shift-tab/arrows/enter exercised at IDLE", now);
            tickWait = 1;
            enter(Phase.V_CANCEL_START);
            return;
        }
        VoiceMessageScreen voice = requireVoiceScreen(client);
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "focus tests need IDLE, got " + currentVoiceState());
                VoiceMessageScreenLayout.Element focused = voice.focusedElementForTest();
                check("focus_initial_start", focused == VoiceMessageScreenLayout.Element.START_RECORDING,
                        "focused=" + focused);
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_TAB, 0, 0));
                tickWait = 1;
                subStep = 1;
            }
            case 1 -> {
                check("focus_tab_to_return",
                        voice.focusedElementForTest() == VoiceMessageScreenLayout.Element.RETURN,
                        "focused=" + voice.focusedElementForTest());
                checkRenderFocusEqual(voice, VoiceMessageScreenLayout.Element.RETURN, "focus_return");
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_TAB, 0, GLFW.GLFW_MOD_SHIFT));
                tickWait = 1;
                subStep = 2;
            }
            case 2 -> {
                check("focus_shift_tab_back",
                        voice.focusedElementForTest() == VoiceMessageScreenLayout.Element.START_RECORDING,
                        "focused=" + voice.focusedElementForTest());
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
                tickWait = 1;
                subStep = 3;
            }
            case 3 -> {
                check("focus_arrow_down",
                        voice.focusedElementForTest() == VoiceMessageScreenLayout.Element.RETURN,
                        "focused=" + voice.focusedElementForTest());
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
                tickWait = 1;
                subStep = 4;
            }
            case 4 -> {
                check("focus_arrow_up",
                        voice.focusedElementForTest() == VoiceMessageScreenLayout.Element.START_RECORDING,
                        "focused=" + voice.focusedElementForTest());
                // Enter executes the focused START_RECORDING (fake immediate start -> RECORDING).
                int starts = fakeRecorder.startCount;
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
                tickWait = 2;
                check("focus_enter_starts", fakeRecorder.startCount == starts + 1
                                && currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "state=" + currentVoiceState());
                subStep = 45;
            }
            case 45 -> {
                // Next tick after a render: lastLayout now describes RECORDING, so the STOP
                // rect is available. Stop -> PREVIEW (immediate encode), then continue with
                // the cancel flow's preview by discarding back to chat and reopening into
                // V_PREVIEW's own recording cycle.
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "focus stop needs RECORDING, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
                tickWait = 2;
                subStep = 5;
            }
            case 5 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "expected PREVIEW after stop, got " + currentVoiceState());
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                subStep = 6;
            }
            case 6 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(voice, VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 2;
                subStep = 7;
            }
            // case 7 is handled at the method head (chat side; see above).
            default -> throw new IllegalStateException("bad focus subStep " + subStep);
        }
    }

    // --- Voice state-machine flows ---------------------------------------------

    private int startsBeforeVoiceOpen = -1;

    private void tickCancelStart(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                startsBeforeVoiceOpen = fakeRecorder.startCount;
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "cancel-start needs IDLE, got " + currentVoiceState());
                check("voice_open_no_recording_start", fakeRecorder.startCount == startsBeforeVoiceOpen,
                        "starts=" + fakeRecorder.startCount + " before=" + startsBeforeVoiceOpen);
                fakeRecorder.holdStart = true;
                clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.STARTING,
                        "expected STARTING, got " + currentVoiceState());
                int discardsBefore = fakeRecorder.discardUpToCount;
                VoiceMessageScreen voice = requireVoiceScreen(client);
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                check("starting_cancel_discard", fakeRecorder.discardUpToCount > discardsBefore,
                        "discardUpTo=" + fakeRecorder.discardUpToCount);
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "expected IDLE after cancel, got " + currentVoiceState());
                // Late start callback must be ignored (stale generation).
                fakeRecorder.releaseStart(client, true);
                fakeRecorder.holdStart = false;
                tickWait = 3;
                subStep = 4;
            }
            case 4 -> {
                check("starting_late_callback_ignored",
                        currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "state=" + currentVoiceState());
                recordPass("voice_cancel_starting", "STARTING Esc-cancel + late callback ignored", now);
                tickWait = 1;
                enter(Phase.V_PREVIEW);
            }
            default -> throw new IllegalStateException("bad cancel subStep " + subStep);
        }
    }

    private void tickPreview(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                fakeRecorder.holdEncode = true;
                clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "expected RECORDING, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.ENCODING,
                        "expected ENCODING, got " + currentVoiceState());
                fakeRecorder.releaseEncode(client);
                fakeRecorder.holdEncode = false;
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "expected PREVIEW, got " + currentVoiceState());
                check("preview_ogg_present", ChatVoiceUi.previewOggBytesForTest() > 0,
                        "oggBytes=" + ChatVoiceUi.previewOggBytesForTest());
                checkRenderFocusEqual(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND, "preview_send");
                // Outside click no-op in PREVIEW.
                VoiceMessageScreen voice = requireVoiceScreen(client);
                int uploads = fakeSend.uploadCount;
                voice.mouseClicked(new MouseButtonEvent(1, 1, new MouseButtonInfo(0, 0)), false);
                tickWait = 1;
                check("preview_outside_noop", fakeSend.uploadCount == uploads
                                && currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "state=" + currentVoiceState());
                captureScreenshot(client, "voice-preview.png");
                recordPass("voice_preview", "RECORDING->ENCODING->PREVIEW via fake encode", now);
                subStep = 4;
            }
            case 4 -> {
                tickWait = 1;
                enter(Phase.V_PLAY);
            }
            default -> throw new IllegalStateException("bad preview subStep " + subStep);
        }
    }

    private void tickPlay(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "play tests need PREVIEW, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.PLAY_PREVIEW);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                check("preview_playing_state",
                        currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW_PLAYING,
                        "state=" + currentVoiceState() + " playing=" + fakePlayback.playing);
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_PREVIEW);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                check("preview_stop_state", currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW
                                && !fakePlayback.playing,
                        "state=" + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.PLAY_PREVIEW);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW_PLAYING,
                        "expected PREVIEW_PLAYING again, got " + currentVoiceState());
                fakePlayback.naturalEnd();
                tickWait = 2;
                subStep = 4;
            }
            case 4 -> {
                check("preview_natural_end", currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "state=" + currentVoiceState());
                recordPass("voice_playback", "play/stop/natural-end exercised", now);
                tickWait = 1;
                enter(Phase.V_DISCARD_CANCEL);
            }
            default -> throw new IllegalStateException("bad play subStep " + subStep);
        }
    }

    private void tickDiscardCancel(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "discard-cancel needs PREVIEW, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.DISCARD);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                check("discard_overlay_open", ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "overlay=" + ChatVoiceUi.overlayForTest());
                check("discard_overlay_initial_focus_cancel",
                        requireVoiceScreen(client).focusedElementForTest() == VoiceMessageScreenLayout.Element.OVERLAY_CANCEL,
                        "focused=" + requireVoiceScreen(client).focusedElementForTest());
                requireVoiceScreen(client).keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                check("discard_overlay_esc_cancels",
                        ChatVoiceUi.overlayForTest() == Overlay.NONE
                                && currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "overlay=" + ChatVoiceUi.overlayForTest() + " state=" + currentVoiceState());
                recordPass("voice_discard_cancel", "DISCARD_CONFIRM Esc -> PREVIEW kept", now);
                tickWait = 1;
                enter(Phase.V_DISCARD);
            }
            default -> throw new IllegalStateException("bad discard-cancel subStep " + subStep);
        }
    }

    private void tickDiscard(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.DISCARD);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 3;
                subStep = 2;
            }
            case 2 -> {
                ChatScreen chat = requireChatScreen(client);
                EditBox input = inputOf(chat);
                check("discard_close_restores_draft",
                        DRAFT_TEXT.equals(input.getValue())
                                && input.getCursorPosition() == DRAFT_CURSOR
                                && highlightOf(input) == DRAFT_HIGHLIGHT,
                        "len=" + input.getValue().length() + " cursor=" + input.getCursorPosition()
                                + " highlight=" + highlightOf(input));
                check("discard_close_clears_preview", !ChatVoiceUi.isPreviewForTest()
                                && !ChatVoiceUi.hasHeldForTest(),
                        "preview=" + ChatVoiceUi.isPreviewForTest() + " held=" + ChatVoiceUi.hasHeldForTest());
                recordPass("voice_discard_close", "DISCARD_CLOSE -> chat draft restored", now);
                // Return-token one-shot: reopening a fresh chat must not re-apply the old draft.
                input.setValue("B296OTHER");
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                client.gui.setScreen(null);
                tickWait = 2;
                subStep = 4;
            }
            case 4 -> {
                ChatScreen chat = new ChatScreen("", false);
                client.gui.setScreen(chat);
                tickWait = 3;
                subStep = 5;
                // stash for the check below via a fresh field read next tick
                pendingChatCheck = chat;
            }
            case 5 -> {
                ChatScreen chat = pendingChatCheck;
                EditBox input = inputOf(chat);
                // Genuine one-shot check: the fresh chat opened in case 4 must start empty.
                // The consumed return token must neither re-apply the restored draft nor
                // the value typed after the return, and no token may remain pending.
                boolean tokenPending = false;
                try {
                    tokenPending = ChatVoiceUi.returnTokenPendingForTest();
                } catch (Throwable ignored) {
                    tokenPending = false;
                }
                check("return_token_one_shot", input.getValue().isEmpty() && !tokenPending,
                        "len=" + input.getValue().length() + " tokenPending=" + tokenPending);
                pendingChatCheck = null;
                tickWait = 1;
                enter(Phase.V_REOPEN2);
            }
            default -> throw new IllegalStateException("bad discard subStep " + subStep);
        }
    }

    private ChatScreen pendingChatCheck;

    private void tickReopen2(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "reopen2 needs IDLE, got " + currentVoiceState());
                beginRecordingToPreview(client);
                tickWait = 2;
                subStep = 30;
            }
            case 30 -> {
                finishRecordingToPreview(client);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "reopen2 needs PREVIEW, got " + currentVoiceState());
                tickWait = 1;
                enter(Phase.V_SEND_UNKNOWN);
            }
            default -> throw new IllegalStateException("bad reopen2 subStep " + subStep);
        }
    }

    private void tickSendUnknown(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                fakeSend.holdUpload = true;
                fakeSend.queryResult = QueryResult.UNKNOWN;
                checkRenderFocusEqual(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND, "send_unknown");
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected SENDING (upload held), got " + currentVoiceState());
                checkHitEqualsCaptured(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND, "send_unknown");
                // Esc rejected while SENDING (upload in flight).
                requireVoiceScreen(client).keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 1;
                check("sending_esc_rejected", client.gui.screen() instanceof VoiceMessageScreen
                                && currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "state=" + currentVoiceState());
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_1);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                // FAKE publish recorded (invoke on fake port only); still SENDING in confirm window.
                check("fake_publish_recorded", fakeSend.publishInvokeCount >= 1,
                        "fakeInvokes=" + fakeSend.publishInvokeCount);
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected SENDING in confirm window, got " + currentVoiceState());
                fakeClock.advance(6_000L);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                check("confirm_window_to_unknown",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN
                                && ChatVoiceUi.heldUnknownForTest() && ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState() + " heldUnknown=" + ChatVoiceUi.heldUnknownForTest());
                captureScreenshot(client, "voice-send-unknown.png");
                recordPass("voice_send_unknown", "fake INJECTED -> 5s window -> SEND_UNKNOWN", now);
                tickWait = 1;
                enter(Phase.V_RECHECK_UNKNOWN);
            }
            default -> throw new IllegalStateException("bad send-unknown subStep " + subStep);
        }
    }

    private void tickRecheckUnknown(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN,
                        "recheck-unknown needs SEND_UNKNOWN, got " + currentVoiceState());
                fakeSend.queryResult = QueryResult.UNKNOWN;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RECHECK);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                check("recheck_unknown_stays",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN
                                && ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState());
                check("recheck_transient_observed", fakeSend.sawRecheckingDuringQuery,
                        "saw SEND_RECHECKING inside fake query=" + fakeSend.sawRecheckingDuringQuery);
                // Esc in SEND_UNKNOWN opens HOLD_CONFIRM; Esc again cancels back.
                requireVoiceScreen(client).keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                check("hold_confirm_opened", ChatVoiceUi.overlayForTest() == Overlay.HOLD_CONFIRM
                                && requireVoiceScreen(client).focusedElementForTest()
                                        == VoiceMessageScreenLayout.Element.OVERLAY_CANCEL,
                        "overlay=" + ChatVoiceUi.overlayForTest());
                requireVoiceScreen(client).keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                check("hold_confirm_cancelled",
                        ChatVoiceUi.overlayForTest() == Overlay.NONE
                                && currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN,
                        "overlay=" + ChatVoiceUi.overlayForTest() + " state=" + currentVoiceState());
                recordPass("voice_recheck_unknown", "UNKNOWN recheck stays; HOLD_CONFIRM cancel ok", now);
                tickWait = 1;
                enter(Phase.V_HOLD_CLOSE);
            }
            default -> throw new IllegalStateException("bad recheck subStep " + subStep);
        }
    }

    private void tickHoldClose(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.HOLD_CLOSE);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.HOLD_CONFIRM,
                        "expected HOLD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 3;
                subStep = 2;
            }
            case 2 -> {
                ChatScreen chat = requireChatScreen(client);
                EditBox input = inputOf(chat);
                check("hold_close_keeps_held", ChatVoiceUi.hasHeldForTest() && ChatVoiceUi.hasParkedHeldForTest(),
                        "held=" + ChatVoiceUi.hasHeldForTest() + " parked=" + ChatVoiceUi.hasParkedHeldForTest());
                check("hold_close_restores_draft", DRAFT_TEXT.equals(input.getValue())
                                && input.getCursorPosition() == DRAFT_CURSOR,
                        "len=" + input.getValue().length() + " cursor=" + input.getCursorPosition());
                check("counters_zero_after_hold",
                        MediaUploadClient.createdCountForTest() == 0L,
                        "created=" + MediaUploadClient.createdCountForTest());
                recordPass("voice_hold_close", "HOLD_CLOSE -> chat, held parked (1)", now);
                tickWait = 1;
                enter(Phase.V_HELD_SESSION);
            }
            default -> throw new IllegalStateException("bad hold-close subStep " + subStep);
        }
    }

    private void tickHeldSession(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "held session reopen must be IDLE, got " + currentVoiceState());
                check("held_parked_visible", ChatVoiceUi.hasParkedHeldForTest(),
                        "parked=" + ChatVoiceUi.hasParkedHeldForTest());
                beginRecordingToPreview(client);
                tickWait = 2;
                subStep = 30;
            }
            case 30 -> {
                finishRecordingToPreview(client);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "held session must reach PREVIEW, got " + currentVoiceState());
                VoiceMessageScreen voice = requireVoiceScreen(client);
                VoiceMessageScreenLayout.Result layout = voice.lastLayoutForTest();
                require(layout != null, "no layout in held session");
                boolean sendEnabled = layout.element(VoiceMessageScreenLayout.Element.SEND)
                        .map(VoiceMessageScreenLayout.PlacedElement::enabled).orElse(false);
                boolean heldNoticeVisible = layout.isVisible(VoiceMessageScreenLayout.Element.HELD_NOTICE);
                int uploads = fakeSend.uploadCount;
                clickElementQuiet(voice, VoiceMessageScreenLayout.Element.SEND);
                tickWait = 2;
                check("held_blocks_new_send", !sendEnabled && heldNoticeVisible
                                && fakeSend.uploadCount == uploads
                                && currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "sendEnabled=" + sendEnabled + " heldNotice=" + heldNoticeVisible
                                + " uploads=" + fakeSend.uploadCount);
                tickWait = 2;
                subStep = 25;
            }
            case 25 -> {
                // Playback still allowed with a parked held (separate tick/render from the
                // disabled-SEND probe above).
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.PLAY_PREVIEW);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                check("held_session_playback_ok",
                        currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW_PLAYING,
                        "state=" + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_PREVIEW);
                tickWait = 1;
                subStep = 4;
            }
            case 4 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "expected PREVIEW after stop, got " + currentVoiceState());
                // HELD_NOTICE click with UNKNOWN query: held and preview both kept.
                fakeSend.queryResult = QueryResult.UNKNOWN;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.HELD_NOTICE);
                tickWait = 2;
                subStep = 5;
            }
            case 5 -> {
                check("held_notice_unknown_keeps_all",
                        ChatVoiceUi.hasHeldForTest() && ChatVoiceUi.isPreviewForTest(),
                        "held=" + ChatVoiceUi.hasHeldForTest() + " preview=" + ChatVoiceUi.isPreviewForTest());
                recordPass("voice_held_session", "new recording/preview/play with 1 parked held; send blocked", now);
                tickWait = 1;
                enter(Phase.V_HELD_DISCARD);
            }
            default -> throw new IllegalStateException("bad held-session subStep " + subStep);
        }
    }

    private void tickHeldDiscard(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "held-discard needs PREVIEW, got " + currentVoiceState());
                fakeSend.queryResult = QueryResult.NOT_SENT;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.HELD_NOTICE);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                // Parked NOT_SENT with a different current preview: held becomes discardable, not yet cleared.
                check("held_notsent_discardable_pending", ChatVoiceUi.hasHeldForTest()
                                && ChatVoiceUi.isPreviewForTest(),
                        "held=" + ChatVoiceUi.hasHeldForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.HELD_NOTICE);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                check("held_explicit_discard", !ChatVoiceUi.hasHeldForTest()
                                && ChatVoiceUi.isPreviewForTest(),
                        "held=" + ChatVoiceUi.hasHeldForTest() + " preview=" + ChatVoiceUi.isPreviewForTest());
                fakeSend.queryResult = QueryResult.UNKNOWN;
                recordPass("voice_held_discard", "fake NOT_SENT -> explicit held discard; preview kept", now);
                tickWait = 1;
                enter(Phase.V_SENT_RETURN);
            }
            default -> throw new IllegalStateException("bad held-discard subStep " + subStep);
        }
    }

    private void tickSentReturn(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "sent-return needs PREVIEW (held cleared), got " + currentVoiceState());
                fakeSend.holdUpload = true;
                fakeSend.queryResult = QueryResult.UNKNOWN;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "sent-return needs SENDING, got " + currentVoiceState());
                sentBaseline = newestMessage(client);
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_2);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected confirm-window SENDING, got " + currentVoiceState());
                fakeClock.advance(6_000L);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN,
                        "sent-return needs SEND_UNKNOWN, got " + currentVoiceState());
                fakeSend.queryResult = QueryResult.SENT;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RECHECK);
                tickWait = 3;
                subStep = 4;
            }
            case 4 -> {
                ChatScreen chat = requireChatScreen(client);
                EditBox input = inputOf(chat);
                boolean historyLine = chatStringsNewerThan(client, sentBaseline).stream()
                        .anyMatch(line -> line.contains("送信しました"));
                check("fake_sent_return_restores_draft",
                        DRAFT_TEXT.equals(input.getValue()) && input.getCursorPosition() == DRAFT_CURSOR,
                        "len=" + input.getValue().length() + " cursor=" + input.getCursorPosition());
                check("fake_sent_return_clears_clip", !ChatVoiceUi.hasHeldForTest()
                                && !ChatVoiceUi.isPreviewForTest(),
                        "held=" + ChatVoiceUi.hasHeldForTest());
                check("fake_sent_history_line_once", historyLine, "historyLineSeen=" + historyLine);
                voiceJson.addProperty("sentViaFakePortOnly", true);
                recordPass("voice_sent_return", "fake SENT -> SENT_RETURN (chat+draft+history line)", now);
                fakeSend.queryResult = QueryResult.UNKNOWN;
                tickWait = 1;
                enter(Phase.V_NOTSENT_RECHECK);
            }
            default -> throw new IllegalStateException("bad sent-return subStep " + subStep);
        }
    }

    private GuiMessage sentBaseline;

    private void tickNotSentRecheck(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "notsent-recheck reopen needs IDLE, got " + currentVoiceState());
                beginRecordingToPreview(client);
                tickWait = 2;
                subStep = 30;
            }
            case 30 -> {
                finishRecordingToPreview(client);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "notsent-recheck needs PREVIEW, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected SENDING, got " + currentVoiceState());
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_3);
                tickWait = 2;
                subStep = 4;
            }
            case 4 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected confirm SENDING, got " + currentVoiceState());
                fakeClock.advance(6_000L);
                tickWait = 2;
                subStep = 5;
            }
            case 5 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN,
                        "expected SEND_UNKNOWN, got " + currentVoiceState());
                fakeSend.queryResult = QueryResult.NOT_SENT;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RECHECK);
                tickWait = 2;
                subStep = 6;
            }
            case 6 -> {
                check("fake_notsent_recheck_to_preview",
                        currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW
                                && !ChatVoiceUi.hasHeldForTest() && !ChatVoiceUi.heldUnknownForTest(),
                        "state=" + currentVoiceState() + " held=" + ChatVoiceUi.hasHeldForTest());
                fakeSend.queryResult = QueryResult.UNKNOWN;
                recordPass("voice_notsent_recheck", "fake recheck NOT_SENT -> PREVIEW (held cleared)", now);
                tickWait = 1;
                enter(Phase.V_SEND_FAILED);
            }
            default -> throw new IllegalStateException("bad notsent-recheck subStep " + subStep);
        }
    }

    private void tickSendFailed(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "send-failed flow needs PREVIEW, got " + currentVoiceState());
                fakeSend.holdUpload = false;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND);
                tickWait = 3;
                subStep = 1;
            }
            case 1 -> {
                check("direct_upload_error_to_send_failed",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_FAILED
                                && ChatVoiceUi.isPreviewForTest() && !ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState() + " held=" + ChatVoiceUi.hasHeldForTest());
                fakeSend.holdUpload = true;
                fakeSend.anchorSuccess = false;
                publishInvokeCountAtAnchorFail = fakeSend.publishInvokeCount;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RESEND);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected resend SENDING, got " + currentVoiceState());
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_4);
                tickWait = 3;
                subStep = 3;
            }
            case 3 -> {
                check("anchor_fail_to_send_failed_no_publish",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_FAILED
                                && ChatVoiceUi.isPreviewForTest() && !ChatVoiceUi.hasHeldForTest()
                                && fakeSend.publishInvokeCount == invokesBaseline(fakeSend),
                        "state=" + currentVoiceState() + " held=" + ChatVoiceUi.hasHeldForTest());
                fakeSend.anchorSuccess = true;
                fakeSend.publishThrows = true;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RESEND);
                tickWait = 2;
                subStep = 4;
            }
            case 4 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "expected publish-throw resend SENDING, got " + currentVoiceState());
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_4);
                tickWait = 3;
                subStep = 5;
            }
            case 5 -> {
                check("publish_throw_to_unknown_held",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_UNKNOWN
                                && ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState() + " held=" + ChatVoiceUi.hasHeldForTest());
                fakeSend.publishThrows = false;
                fakeSend.queryResult = QueryResult.NOT_SENT;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.RECHECK);
                tickWait = 2;
                subStep = 6;
            }
            case 6 -> {
                check("publish_throw_recheck_notsent_preview",
                        currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW
                                && !ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState());
                fakeSend.queryResult = QueryResult.UNKNOWN;
                recordPass("voice_send_failed_paths", "direct NOT_SENT / anchor-fail / publish-throw paths", now);
                tickWait = 1;
                subStep = 7;
            }
            case 7 -> {
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.DISCARD);
                tickWait = 2;
                subStep = 8;
            }
            case 8 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 3;
                subStep = 9;
            }
            case 9 -> {
                requireChatScreen(client);
                tickWait = 1;
                enter(Phase.V_WATCHDOG);
            }
            default -> throw new IllegalStateException("bad send-failed subStep " + subStep);
        }
    }

    private int invokesBaseline(FakeSend send) {
        // publish invokes must not have grown beyond the count recorded before the anchor-fail
        // resend; FakeSend.publishInvokeCount is cumulative, so compare against the value
        // captured at subStep 1 via publishInvokeCountAtAnchorFail.
        return publishInvokeCountAtAnchorFail;
    }

    private int publishInvokeCountAtAnchorFail;
    private int watchdogCancelsBefore;
    private int watchdogInvokesBefore;

    private void tickWatchdog(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "watchdog reopen needs IDLE, got " + currentVoiceState());
                beginRecordingToPreview(client);
                tickWait = 2;
                subStep = 30;
            }
            case 30 -> {
                finishRecordingToPreview(client);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "watchdog needs PREVIEW, got " + currentVoiceState());
                fakeSend.candidateCount = 1;
                fakeSend.holdUpload = true;
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.SEND);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.SENDING,
                        "watchdog needs SENDING, got " + currentVoiceState());
                watchdogCancelsBefore = fakeSend.cancelCount;
                watchdogInvokesBefore = fakeSend.publishInvokeCount;
                fakeClock.advance(47_000L);
                // Let ChatVoiceUi.tick observe the expired deadline on later client ticks
                // before releasing the late upload callback.
                tickWait = 4;
                subStep = 31;
            }
            case 31 -> {
                check("watchdog_cancel_called", fakeSend.cancelCount > watchdogCancelsBefore,
                        "cancels=" + fakeSend.cancelCount);
                // Late UPLOADED after watchdog expiry must be ignored (no publish). The
                // callback is posted via client.execute, so judge it on a later tick.
                fakeSend.releaseUpload(client, SendOutcome.UPLOADED, ASSET_1);
                tickWait = 3;
                subStep = 32;
            }
            case 32 -> {
                check("watchdog_late_upload_no_publish",
                        fakeSend.publishInvokeCount == watchdogInvokesBefore,
                        "invokes=" + fakeSend.publishInvokeCount);
                subStep = 4;
            }
            case 4 -> {
                check("watchdog_settles_send_failed",
                        currentVoiceState() == VoiceMessageScreenModel.State.SEND_FAILED
                                && ChatVoiceUi.isPreviewForTest() && !ChatVoiceUi.hasHeldForTest(),
                        "state=" + currentVoiceState());
                recordPass("voice_watchdog", "fake-clock upload deadline -> cancel; late UPLOADED ignored", now);
                tickWait = 1;
                subStep = 5;
            }
            case 5 -> {
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.DISCARD);
                tickWait = 2;
                subStep = 6;
            }
            case 6 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 3;
                subStep = 7;
            }
            case 7 -> {
                requireChatScreen(client);
                tickWait = 1;
                enter(Phase.V_ENC_DEADLINE);
            }
            default -> throw new IllegalStateException("bad watchdog subStep " + subStep);
        }
    }

    private void tickEncDeadline(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "enc-deadline reopen needs IDLE, got " + currentVoiceState());
                fakeRecorder.holdEncode = true;
                clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "expected RECORDING, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.ENCODING,
                        "expected ENCODING, got " + currentVoiceState());
                requireVoiceScreen(client).keyPressed(new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 1;
                check("encoding_esc_rejected", currentVoiceState() == VoiceMessageScreenModel.State.ENCODING
                                && client.gui.screen() instanceof VoiceMessageScreen,
                        "state=" + currentVoiceState());
                fakeClock.advance(6_000L);
                tickWait = 3;
                subStep = 4;
            }
            case 4 -> {
                check("encoding_deadline_to_idle",
                        currentVoiceState() == VoiceMessageScreenModel.State.IDLE
                                && !ChatVoiceUi.isPreviewForTest(),
                        "state=" + currentVoiceState() + " notice=" + ChatVoiceUi.localNoticeForTest());
                fakeRecorder.releaseEncode(client);
                fakeRecorder.holdEncode = false;
                tickWait = 3;
                subStep = 5;
            }
            case 5 -> {
                check("encoding_late_result_ignored",
                        currentVoiceState() == VoiceMessageScreenModel.State.IDLE
                                && !ChatVoiceUi.isPreviewForTest(),
                        "state=" + currentVoiceState());
                recordPass("voice_encoding_deadline", "ENCODING Esc reject + 5s deadline + late ignored", now);
                tickWait = 1;
                enter(Phase.V_EMPTY_ENCODE);
            }
            default -> throw new IllegalStateException("bad enc-deadline subStep " + subStep);
        }
    }

    private void tickEmptyEncode(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "empty-encode needs IDLE, got " + currentVoiceState());
                fakeRecorder.encodeResult =
                        new VoiceMessagePorts.EncodeResult(0, new byte[0], 0, new byte[0], true);
                clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "expected RECORDING, got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
                tickWait = 3;
                subStep = 2;
            }
            case 2 -> {
                check("empty_recording_to_idle",
                        currentVoiceState() == VoiceMessageScreenModel.State.IDLE
                                && !ChatVoiceUi.isPreviewForTest(),
                        "state=" + currentVoiceState() + " notice=" + ChatVoiceUi.localNoticeForTest());
                fakeRecorder.encodeResult =
                        new VoiceMessagePorts.EncodeResult(1600, new byte[0], 1000, new byte[64], true);
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "expected RECORDING (failed encode), got " + currentVoiceState());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
                tickWait = 3;
                subStep = 4;
            }
            case 4 -> {
                check("failed_encode_to_idle",
                        currentVoiceState() == VoiceMessageScreenModel.State.IDLE
                                && !ChatVoiceUi.isPreviewForTest(),
                        "state=" + currentVoiceState());
                fakeRecorder.encodeResult = FakeRecorder.okEncode();
                recordPass("voice_empty_and_failed_encode", "empty + failed encode -> IDLE, no preview", now);
                tickWait = 1;
                enter(Phase.V_SHRINK);
            }
            default -> throw new IllegalStateException("bad empty-encode subStep " + subStep);
        }
    }

    private void tickShrink(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "shrink test needs IDLE, got " + currentVoiceState());
                clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING,
                        "shrink test needs RECORDING, got " + currentVoiceState());
                Window window = client.getWindow();
                if (window != null) {
                    window.setGuiScale(1);
                    window.setWindowed(319, 240);
                }
                requireVoiceScreen(client).resize(319, 240);
                tickWait = 3;
                subStep = 2;
            }
            case 2 -> {
                VoiceMessageScreenModel.State state = currentVoiceState();
                check("shrink_recording_stops_to_preview_path",
                        state == VoiceMessageScreenModel.State.ENCODING
                                || state == VoiceMessageScreenModel.State.PREVIEW,
                        "state=" + state);
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "expected PREVIEW at 319x240, got " + currentVoiceState());
                VoiceMessageScreen voice = requireVoiceScreen(client);
                VoiceMessageScreenLayout.Result layout = voice.lastLayoutForTest();
                require(layout != null, "no layout after shrink");
                boolean sendEnabled = layout.element(VoiceMessageScreenLayout.Element.SEND)
                        .map(VoiceMessageScreenLayout.PlacedElement::enabled).orElse(false);
                check("shrink_insufficient_disables_send", layout.layoutInsufficient() && !sendEnabled,
                        "insufficient=" + layout.layoutInsufficient() + " sendEnabled=" + sendEnabled);
                captureScreenshot(client, "voice-preview-319x240.png");
                // Scroll ownership at this small size (content taller than the panel):
                // wheel down, then PageUp/PageDown, then Tab ensureVisible.
                boolean wheelConsumed = voice.mouseScrolled(160, 120, 0, -1);
                check("voice_wheel_scroll", wheelConsumed && layout.maxScroll() > 0
                                && voice.scrollOffsetForTest() > 0,
                        "consumed=" + wheelConsumed + " maxScroll=" + layout.maxScroll()
                                + " scroll=" + voice.scrollOffsetForTest());
                tickWait = 2;
                subStep = 36;
            }
            case 36 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                int before = voice.scrollOffsetForTest();
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_PAGE_UP, 0, 0));
                int afterUp = voice.scrollOffsetForTest();
                voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0));
                int afterDown = voice.scrollOffsetForTest();
                check("voice_pageup_pagedown_scroll", afterUp <= before && afterDown >= afterUp,
                        "before=" + before + " up=" + afterUp + " down=" + afterDown);
                for (int i = 0; i < 5; i++) {
                    voice.keyPressed(new KeyEvent(GLFW.GLFW_KEY_TAB, 0, 0));
                }
                tickWait = 2;
                subStep = 37;
            }
            case 37 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                VoiceMessageScreenLayout.Element focused = voice.focusedElementForTest();
                VoiceMessageScreenLayout.Result layout = voice.lastLayoutForTest();
                boolean visible = focused != null && layout != null && layout.isVisible(focused)
                        && voice.lastRenderRectForTest(focused).isPresent();
                check("voice_focus_ensure_visible", visible,
                        "focused=" + focused + " scroll=" + voice.scrollOffsetForTest());
                // Invisible-region hit check: a point far outside any visible element must not hit.
                boolean hitOutside = voice.mouseClicked(new MouseButtonEvent(1, 1, new MouseButtonInfo(0, 0)), false);
                check("voice_outside_hit_none", !hitOutside, "consumed=" + hitOutside);
                tickWait = 1;
                subStep = 4;
            }
            case 4 -> {
                // Restore 640x360@2; PREVIEW survives, send re-enables.
                Window window = client.getWindow();
                if (window != null) {
                    window.setGuiScale(2);
                    window.setWindowed(1280, 720);
                }
                requireVoiceScreen(client).resize(640, 360);
                tickWait = 3;
                subStep = 5;
            }
            case 5 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "expected PREVIEW after restore, got " + currentVoiceState());
                VoiceMessageScreenLayout.Result layout = requireVoiceScreen(client).lastLayoutForTest();
                boolean sendEnabled = layout != null
                        && layout.element(VoiceMessageScreenLayout.Element.SEND)
                                .map(VoiceMessageScreenLayout.PlacedElement::enabled).orElse(false);
                check("shrink_restore_send_enabled", sendEnabled, "sendEnabled=" + sendEnabled);
                recordPass("voice_shrink_recording", "recording shrink -> PREVIEW kept; restore re-enables", now);
                subStep = 6;
            }
            case 6 -> {
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.DISCARD);
                tickWait = 2;
                subStep = 7;
            }
            case 7 -> {
                require(ChatVoiceUi.overlayForTest() == Overlay.DISCARD_CONFIRM,
                        "expected DISCARD_CONFIRM, got " + ChatVoiceUi.overlayForTest());
                clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.OVERLAY_CONFIRM);
                tickWait = 3;
                subStep = 8;
            }
            case 8 -> {
                requireChatScreen(client);
                tickWait = 1;
                enter(Phase.V_TERMINATE);
            }
            default -> throw new IllegalStateException("bad shrink subStep " + subStep);
        }
    }

    private void tickTerminate(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                ChatScreen chat = requireChatScreen(client);
                setDraft(chat);
                openVoiceFromChat(client, chat);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                VoiceMessageScreen voice = requireVoiceScreen(client);
                require(currentVoiceState() == VoiceMessageScreenModel.State.IDLE,
                        "terminate test needs IDLE, got " + currentVoiceState());
                beginRecordingToPreview(client);
                tickWait = 2;
                subStep = 30;
            }
            case 30 -> {
                finishRecordingToPreview(client);
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                require(currentVoiceState() == VoiceMessageScreenModel.State.PREVIEW,
                        "terminate test needs PREVIEW, got " + currentVoiceState());
                ChatVoiceUi.terminateExternal(CloseReason.FORCED);
                tickWait = 3;
                subStep = 3;
            }
            case 3 -> {
                check("forced_terminate_clears_session",
                        !(client.gui.screen() instanceof VoiceMessageScreen)
                                && !ChatVoiceUi.isPreviewForTest() && !ChatVoiceUi.hasHeldForTest(),
                        "screen=" + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
                // Final counter accounting: fake invokes must explain every publish attempt.
                // Save the pre-clear values now: clearTestPortsForTest() resets
                // ChatVoiceUi's publish counter to 0, so FINISH/report must use these
                // finalized values instead of recomputing after the clear.
                long publishAttempts = ChatVoiceUi.publishAttemptsForTest();
                long fakeInvokes = fakeSend.publishInvokeCount;
                long created = MediaUploadClient.createdCountForTest();
                savedPublishAttempts = publishAttempts;
                savedFakeInvokes = fakeInvokes;
                savedCreatedCount = created;
                countersFinalized = true;
                voiceJson.addProperty("publishAttemptsTotal", publishAttempts);
                voiceJson.addProperty("fakePublishInvokes", fakeInvokes);
                voiceJson.addProperty("realPublishAttempts", publishAttempts - fakeInvokes);
                voiceJson.addProperty("mediaUploadClientCreated", created);
                voiceJson.addProperty("fakeUploadCalls", fakeSend.uploadCount);
                voiceJson.addProperty("fakeCancelUploadCalls", fakeSend.cancelCount);
                voiceJson.addProperty("fakeQueryCalls", fakeSend.queryCount);
                check("no_real_publish_or_upload",
                        created == 0L && publishAttempts - fakeInvokes == 0L,
                        "created=" + created + " publishAttempts=" + publishAttempts + " fakeInvokes=" + fakeInvokes);
                ChatVoiceUi.clearTestPortsForTest();
                boolean prodAgain = false;
                try {
                    prodAgain = ChatVoiceUi.isProductionSendPortForTest();
                } catch (Throwable ignored) {
                    prodAgain = false;
                }
                check("production_port_restored", prodAgain, "production=" + prodAgain);
                recordPass("voice_terminate_forced", "FORCED cleanup + fake-only accounting + ports cleared", now);
                tickWait = 1;
                enter(Phase.EMOJI_SETUP);
            }
            default -> throw new IllegalStateException("bad terminate subStep " + subStep);
        }
    }

    // --- Emoji phase -------------------------------------------------------------

    private void tickEmojiSetup(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                // Ensure a fitting window for emoji checks.
                Window window = client.getWindow();
                if (window != null) {
                    if (window.getGuiScale() != 2) {
                        window.setGuiScale(2);
                    }
                    if (window.getScreenWidth() != 1280 || window.getScreenHeight() != 720) {
                        window.setWindowed(1280, 720);
                    }
                }
                if (!(client.gui.screen() instanceof ChatScreen)) {
                    if (++subTicks > 100) {
                        throw new IllegalStateException("EMOJI_SETUP: chat screen never opened");
                    }
                    client.gui.setScreen(new ChatScreen("", false));
                    tickWait = 2;
                    return;
                }
                ChatScreen chat = (ChatScreen) client.gui.screen();
                chat.resize(640, 360);
                subTicks = 0;
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                ChatScreen chat = requireChatScreen(client);
                if (chat.width != 640 || chat.height != 360) {
                    if (++subTicks > 100) {
                        throw new IllegalStateException("EMOJI_SETUP: screen never settled at 640x360");
                    }
                    chat.resize(640, 360);
                    tickWait = 1;
                    return;
                }
                subTicks = 0;
                DiscordEmojiCatalog.Catalog catalog = DiscordEmojiClientState.get().catalog();
                List<DiscordEmojiCatalog.Entry> usable = catalog == null ? List.of() : catalog.usableEmojis();
                if (usable.isEmpty()) {
                    // Bounded wait: 45 polls x ~0.55s ≈ 25s max (was ~120s at 400x5tick).
                    if (++subTicks > 45) {
                        emojiCatalogAvailable = false;
                        emojiJson.addProperty("catalogAvailable", false);
                        check("emoji_catalog_available", false, "usable=0 after wait");
                        recordPass("emoji_setup", "chat ready at 640x360; catalog unavailable (see checks)", now);
                        tickWait = 1;
                        enter(Phase.EMOJI_TRACK);
                        return;
                    }
                    tickWait = 10;
                    return;
                }
                emojiCatalogAvailable = true;
                String rawAlias = usable.get(0).alias() == null ? "" : usable.get(0).alias();
                emojiFirstAlias = rawAlias.replaceFirst("^:+", "");
                emojiJson.addProperty("catalogAvailable", true);
                emojiJson.addProperty("usableCount", usable.size());
                check("emoji_catalog_available", true, "usable=" + usable.size());
                recordPass("emoji_setup", "chat ready at 640x360; catalog usable=" + usable.size(), now);
                tickWait = 1;
                enter(Phase.EMOJI_TRACK);
            }
            default -> throw new IllegalStateException("bad emoji-setup subStep " + subStep);
        }
    }

    private void tickEmojiTrack(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                ChatEmojiUi.setChatInputForTest("B296ONE");
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                checkInputTopY(chat, 1, "track_1line");
                ChatEmojiUi.setChatInputForTest("B296ONE\nB296TWO");
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                checkInputTopY(chat, 2, "track_2lines");
                StringBuilder many = new StringBuilder();
                for (int i = 0; i < 30; i++) {
                    if (i > 0) {
                        many.append('\n');
                    }
                    many.append("B296L").append(i);
                }
                ChatEmojiUi.setChatInputForTest(many.toString());
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                checkInputTopY(chat, 30, "track_30lines_clamped");
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                if (res != null) {
                    emojiJson.addProperty("track30AvailableHeight", res.availableHeight());
                    emojiJson.addProperty("track30PickerState", res.pickerState().name());
                }
                recordPass("emoji_tracking", "inputTopY follows ChatMultilineText for 1/2/30 lines", now);
                tickWait = 1;
                enter(Phase.EMOJI_COMPLETE);
            }
            default -> throw new IllegalStateException("bad emoji-track subStep " + subStep);
        }
    }

    private void checkInputTopY(ChatScreen chat, int totalLines, String label) {
        EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
        require(res != null, label + ": no resolution recorded at edited entrance");
        int lh = lineHeightOf(chat);
        int rows = ChatMultilineText.visibleRows(totalLines, chat.height, lh);
        int expectedTopY = ChatMultilineText.widgetY(chat.height, rows, lh);
        int expectedAnchor = ChatOverlayAnchor.anchorBottom(expectedTopY, chat.height);
        check(label, res.inputTopY() == expectedTopY && res.anchorBottom() == expectedAnchor,
                "inputTopY=" + res.inputTopY() + " expected=" + expectedTopY
                        + " anchorBottom=" + res.anchorBottom() + " expectedAnchor=" + expectedAnchor
                        + " rows=" + rows);
        check(label + "_invariants",
                (res.pickerState() == EmojiResolution.PickerState.VALID || res.pickerVisibleRows() == 0)
                        && (res.autocompleteState() != EmojiResolution.AutocompleteState.VALID
                                || res.autocompleteRows() >= 0),
                "pickerRows=" + res.pickerVisibleRows() + " acRows=" + res.autocompleteRows());
    }

    private void tickEmojiComplete(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                if (!emojiCatalogAvailable || emojiFirstAlias.isBlank()) {
                    emojiJson.addProperty("autocompleteChecks", "skipped-no-catalog");
                    tickWait = 1;
                    enter(Phase.EMOJI_VANILLA);
                    return;
                }
                String prefix = emojiFirstAlias.length() > 2 ? emojiFirstAlias.substring(0, 2) : emojiFirstAlias;
                ChatEmojiUi.setChatInputForTest(":" + prefix);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                int rows = ChatEmojiUi.autocompleteMatchCountForTest();
                check("autocomplete_visible_rows", res != null
                                && res.autocompleteState() == EmojiResolution.AutocompleteState.VALID
                                && rows > 0 && res.autocompleteRows() == rows,
                        "state=" + (res == null ? "null" : res.autocompleteState())
                                + " rows=" + rows + " resRows=" + (res == null ? -1 : res.autocompleteRows()));
                if (res != null) {
                    int expected = EmojiPickerLayout.autocompleteLayoutAnchored(
                                    chat.width, chat.height, res.matchCount(), res.inputTopY())
                            .rowCount();
                    check("autocomplete_rows_truncation_formula", res.autocompleteRows() == expected,
                            "rows=" + res.autocompleteRows() + " expected=" + expected
                                    + " matchCount=" + res.matchCount());
                }
                // Capture while the VALID candidate rows are still displayed (before any
                // key consumes/applies a selection). Case 0 already settled 2 ticks above,
                // so the rendered frame shows the candidate list.
                captureScreenshot(client, "emoji-autocomplete.png");
                boolean downConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
                tickWait = 1;
                check("autocomplete_down_consumed", downConsumed, "consumed=" + downConsumed);
                subStep = 2;
            }
            case 2 -> {
                boolean upConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
                check("autocomplete_up_consumed", upConsumed, "consumed=" + upConsumed);
                tickWait = 1;
                subStep = 3;
            }
            case 3 -> {
                // Cursor-only recompute: move cursor before the colon query, entrance recomputes.
                input.setCursorPosition(0);
                ChatEmojiUi.onChatEdited(input);
                tickWait = 1;
                int rows = ChatEmojiUi.autocompleteMatchCountForTest();
                check("autocomplete_cursor_only_recompute", rows == 0, "rows=" + rows);
                subStep = 4;
            }
            case 4 -> {
                ChatEmojiUi.setChatInputForTest(":" + (emojiFirstAlias.length() > 2
                        ? emojiFirstAlias.substring(0, 2) : emojiFirstAlias));
                tickWait = 1;
                subStep = 5;
            }
            case 5 -> {
                boolean tabConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_TAB, 0, 0));
                tickWait = 1;
                check("autocomplete_tab_consumed", tabConsumed, "consumed=" + tabConsumed);
                subStep = 6;
            }
            case 6 -> {
                // Invisible candidate: plain text without a query never consumes Enter/Tab.
                ChatEmojiUi.setChatInputForTest("plain296");
                tickWait = 1;
                subStep = 7;
            }
            case 7 -> {
                boolean enterConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_ENTER, 0, 0));
                boolean tabConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_TAB, 0, 0));
                check("autocomplete_invisible_no_consume", !enterConsumed && !tabConsumed,
                        "enter=" + enterConsumed + " tab=" + tabConsumed);
                recordPass("emoji_autocomplete", "autocomplete consume/non-consume via key entrances", now);
                tickWait = 1;
                subStep = 8;
            }
            case 8 -> {
                tickWait = 1;
                enter(Phase.EMOJI_VANILLA);
            }
            default -> throw new IllegalStateException("bad emoji-complete subStep " + subStep);
        }
    }

    private void tickEmojiVanilla(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                // PD14-02: a bare "/" reliably yields vanilla command suggestions (empty
                // literal prefix matches every root literal). "/he296" never matches a
                // literal, so CommandSuggestions.isVisible() would stay false.
                ChatEmojiUi.setChatInputForTest("/");
                tickWait = 10;
                subStep = 1;
            }
            case 1 -> {
                boolean visible = vanillaSuggestionsVisible(chat);
                if (!visible) {
                    // Bounded poll: 36 x ~0.55s ≈ 20s max (was ~40s at 200x3tick).
                    if (++subTicks > 36) {
                        // Vanilla suggestions never became visible: record honestly and move on.
                        check("vanilla_suggestions_visible", false, "isVisible()=false after poll");
                        emojiJson.addProperty("vanillaVisible", false);
                        recordPass("emoji_vanilla", "vanilla suggestions not visible (recorded)", now);
                        tickWait = 1;
                        enter(Phase.EMOJI_BUTTONS);
                        return;
                    }
                    tickWait = 10;
                    return;
                }
                subTicks = 0;
                emojiJson.addProperty("vanillaVisible", true);
                check("vanilla_suggestions_visible", true, "isVisible()=true");
                ChatEmojiUi.onChatEdited(input);
                tickWait = 1;
                subStep = 2;
            }
            case 2 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                check("vanilla_priority_resolution", res != null
                                && res.autocompleteState() == EmojiResolution.AutocompleteState.VANILLA_PRIORITY
                                && res.autocompleteRows() == 0 && res.vanillaKeyPriority(),
                        "state=" + (res == null ? "null" : res.autocompleteState()));
                boolean upConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
                check("vanilla_up_not_consumed_by_fugu", !upConsumed, "consumed=" + upConsumed);
                boolean downConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
                check("vanilla_down_not_consumed_by_fugu", !downConsumed, "consumed=" + downConsumed);
                // Multiline Up/Down guard is checked separately (case 25/26): it needs the
                // suggestions to remain visible with a two-line input.
                tickWait = 1;
                subStep = 25;
            }
            case 25 -> {
                // PD15-01 staging (raw setup): case 0-2 established vanilla suggestions with
                // the single-line input "/". Setting a multiline value through the responder
                // would recompute suggestions against "\nsecond296" and hide them, so the
                // multiline value is installed via the raw accessor setter WITHOUT
                // onValueChange. The (stale) visible suggestions state is preserved.
                MultilineChatAccessor accessor = (MultilineChatAccessor) (Object) input;
                accessor.fugu$setValue("/\nsecond296");
                input.setCursorPosition(1);
                input.setHighlightPos(1);
                ChatInputEnhancements.syncLayout(chat, input);
                emojiJson.addProperty("multilineVanillaStaging",
                        "raw-setter setup after single-line '/' established visible suggestions; "
                                + "responder intentionally not run so stale-visible state is kept");
                tickWait = 3;
                subStep = 26;
            }
            case 26 -> {
                boolean staleVisible = vanillaSuggestionsVisible(chat);
                boolean blocksKeys = false;
                try {
                    blocksKeys = ChatEmojiUi.vanillaPriorityBlocksFuguKeys(chat);
                } catch (Throwable ignored) {
                    blocksKeys = false;
                }
                check("vanilla_multiline_staging_established", staleVisible && blocksKeys,
                        "visible=" + staleVisible + " blocksFuguKeys=" + blocksKeys);
                if (!staleVisible || !blocksKeys) {
                    check("vanilla_multiline_up_guarded", false, "staging not established; guard not exercised");
                    check("vanilla_multiline_down_guarded", false, "staging not established; guard not exercised");
                    subStep = 27;
                    return;
                }
                // DOWN from line 1 col 1 (offset 1): without the guard, multiline row
                // movement would move the cursor to line 2, so unchanged is non-vacuous.
                int beforeDown = input.getCursorPosition();
                chat.keyPressed(new KeyEvent(GLFW.GLFW_KEY_DOWN, 0, 0));
                tickWait = 1;
                check("vanilla_multiline_down_guarded", input.getCursorPosition() == beforeDown,
                        "cursor=" + input.getCursorPosition() + " before=" + beforeDown);
                // UP from line 2 col 1 (offset 3): without the guard it would move to line 1.
                input.setCursorPosition(3);
                input.setHighlightPos(3);
                int beforeUp = input.getCursorPosition();
                chat.keyPressed(new KeyEvent(GLFW.GLFW_KEY_UP, 0, 0));
                tickWait = 1;
                check("vanilla_multiline_up_guarded", input.getCursorPosition() == beforeUp,
                        "cursor=" + input.getCursorPosition() + " before=" + beforeUp);
                subStep = 27;
            }
            case 27 -> {
                // Restore the reliable single-line "/" input for the suppressed-picker check.
                ChatEmojiUi.setChatInputForTest("/");
                ChatEmojiUi.onChatEdited(input);
                tickWait = 3;
                subStep = 28;
            }
            case 28 -> {
                // Open picker (setup entrance) under vanilla priority: suppressed frame-only.
                // "smile296" is intentional here: FRAME_ONLY draws only the search string
                // (no entries), so a no-match query is fine and proves the well text renders.
                ChatEmojiUi.setSearchQueryForTest("smile296");
                ChatEmojiUi.setPickerOpenForTest(chat, input, true);
                tickWait = 2;
                subStep = 4;
            }
            case 4 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                check("vanilla_suppressed_frame_only", ChatEmojiUi.isPickerOpenForTest()
                                && res != null
                                && res.pickerState() == EmojiResolution.PickerState.VANILLA_SUPPRESSED
                                && res.pickerVisibleRows() == 0
                                && res.drawMode() == EmojiResolution.DrawMode.FRAME_ONLY,
                        "open=" + ChatEmojiUi.isPickerOpenForTest()
                                + " state=" + (res == null ? "null" : res.pickerState()));
                captureScreenshot(client, "emoji-frame-only.png");
                boolean escConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 1;
                check("vanilla_suppressed_escape_closes", escConsumed && !ChatEmojiUi.isPickerOpenForTest()
                                && "smile296".equals(searchQueryOf()),
                        "esc=" + escConsumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                recordPass("emoji_vanilla", "vanilla priority: no Fugu draw/consume; suppressed picker frame-only", now);
                tickWait = 1;
                enter(Phase.EMOJI_BUTTONS);
            }
            default -> throw new IllegalStateException("bad emoji-vanilla subStep " + subStep);
        }
    }

    private void tickEmojiButtons(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                // PF2-C-01: pick the picker query against the live catalog so the open
                // screenshot cannot silently pass with an empty (no-match) result list.
                // Prefer "image"; otherwise fall back to the first usable entry's alias.
                DiscordEmojiClientState emojiState = DiscordEmojiClientState.get();
                if (!emojiState.searchUsable(PICKER_QUERY_FALLBACK, 512).isEmpty()) {
                    pickerQuery = PICKER_QUERY_FALLBACK;
                } else {
                    var usable = emojiState.searchUsable("", 512);
                    String alias = usable.isEmpty() || usable.get(0).alias() == null
                            ? ""
                            : usable.get(0).alias().replaceFirst("^:+", "");
                    pickerQuery = alias.isBlank() ? PICKER_QUERY_FALLBACK : alias;
                }
                int matches = emojiState.searchUsable(pickerQuery, 512).size();
                check("picker_query_matches_catalog", matches > 0,
                        "queryLen=" + pickerQuery.length() + " matches=" + matches);
                // Case 1: closed + no vanilla priority + fit -> button opens (true).
                ChatEmojiUi.setChatInputForTest("plain296");
                ChatEmojiUi.setSearchQueryForTest(pickerQuery);
                if (ChatEmojiUi.isPickerOpenForTest()) {
                    ChatEmojiUi.setPickerOpenForTest(chat, input, false);
                }
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                check("button_closed_opens", consumed && ChatEmojiUi.isPickerOpenForTest(),
                        "consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                // Settle >=2 ticks so the next rendered frame actually shows the open picker
                // before capturing (same-tick capture would show the previous closed frame).
                tickWait = 3;
                subStep = 15;
            }
            case 15 -> {
                captureScreenshot(client, "emoji-picker-open.png");
                tickWait = 2;
                subStep = 2;
            }
            case 2 -> {
                // Case 4 (open): button closes normally (true), query kept.
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                check("button_open_closes_normally", consumed && !ChatEmojiUi.isPickerOpenForTest()
                                && pickerQuery.equals(searchQueryOf()),
                        "consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest()
                                + " queryLen=" + queryLen(searchQueryOf()));
                subStep = 3;
            }
            case 3 -> {
                // Case 2: closed + vanilla priority ("/" visible) -> button does not open (false).
                ChatEmojiUi.setChatInputForTest("/");
                tickWait = 5;
                subStep = 4;
            }
            case 4 -> {
                if (!vanillaSuggestionsVisible(chat)) {
                    // Bounded poll: 36 x ~0.55s ≈ 20s max.
                    if (++subTicks > 36) {
                        // Cannot establish vanilla priority here; record and continue to NO_FIT cases.
                        check("button_vanilla_priority_blocked", false, "vanilla not visible; case not established");
                        subTicks = 0;
                        subStep = 5;
                        return;
                    }
                    tickWait = 10;
                    return;
                }
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                check("button_vanilla_priority_blocked", !consumed && !ChatEmojiUi.isPickerOpenForTest()
                                && pickerQuery.equals(searchQueryOf()),
                        "consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                subStep = 5;
            }
            case 5 -> {
                // Case 3: closed + NO_FIT (many lines) -> button does not open (false), query kept.
                StringBuilder many = new StringBuilder();
                for (int i = 0; i < 40; i++) {
                    if (i > 0) {
                        many.append('\n');
                    }
                    many.append("B296L").append(i);
                }
                ChatEmojiUi.setChatInputForTest(many.toString());
                tickWait = 2;
                subStep = 6;
            }
            case 6 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                check("button_nofit_blocked", res != null
                                && res.pickerState() == EmojiResolution.PickerState.NO_FIT
                                && !consumed && !ChatEmojiUi.isPickerOpenForTest()
                                && pickerQuery.equals(searchQueryOf()),
                        "state=" + (res == null ? "null" : res.pickerState())
                                + " consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                subStep = 7;
            }
            case 7 -> {
                // Escape x NO_FIT + open-button x NO_FIT staging: open the picker at fit size,
                // then change fit between entrances (responder swapped only for the staging
                // setValue so no edited entrance closes it first), then use the real entrances.
                ChatEmojiUi.setChatInputForTest("plain296");
                ChatEmojiUi.setSearchQueryForTest(pickerQuery);
                tickWait = 2;
                subStep = 8;
            }
            case 8 -> {
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                require(consumed && ChatEmojiUi.isPickerOpenForTest(), "staging: picker did not open");
                stageNoFitBetweenEntrances(chat, input);
                subStep = 9;
            }
            case 9 -> {
                boolean escConsumed = ChatEmojiUi.onKeyPressed(chat, input,
                        new KeyEvent(GLFW.GLFW_KEY_ESCAPE, 0, 0));
                tickWait = 2;
                check("escape_nofit_closes_normally", escConsumed && !ChatEmojiUi.isPickerOpenForTest()
                                && pickerQuery.equals(searchQueryOf())
                                && client.gui.screen() instanceof ChatScreen,
                        "esc=" + escConsumed + " open=" + ChatEmojiUi.isPickerOpenForTest()
                                + " queryLen=" + queryLen(searchQueryOf()));
                restoreResponder(chat, input);
                subStep = 10;
            }
            case 10 -> {
                // Open-button x NO_FIT: reopen at fit, stage NO_FIT again, button closes normally.
                ChatEmojiUi.setChatInputForTest("plain296");
                tickWait = 2;
                subStep = 11;
            }
            case 11 -> {
                boolean opened = clickEmojiButton(chat, input);
                tickWait = 2;
                require(opened && ChatEmojiUi.isPickerOpenForTest(), "staging2: picker did not open");
                stageNoFitBetweenEntrances(chat, input);
                subStep = 12;
            }
            case 12 -> {
                boolean consumed = clickEmojiButton(chat, input);
                tickWait = 2;
                check("button_open_nofit_closes_normally", consumed && !ChatEmojiUi.isPickerOpenForTest()
                                && pickerQuery.equals(searchQueryOf()),
                        "consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                restoreResponder(chat, input);
                recordPass("emoji_buttons", "toggle cases: open / vanilla-blocked / NO_FIT-blocked / open-close / Escape x NO_FIT", now);
                tickWait = 1;
                enter(Phase.EMOJI_NOFIT_CLOSE);
            }
            default -> throw new IllegalStateException("bad emoji-buttons subStep " + subStep);
        }
    }

    private void stageNoFitBetweenEntrances(ChatScreen chat, EditBox input) {
        // Swap the responder out so setValue does not run an edited entrance, change to a
        // many-line value (NO_FIT at 640x360), then the next real entrance (key/click)
        // observes pickerOpen=true with a NO_FIT pure resolution.
        input.setResponder(value -> {});
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            if (i > 0) {
                many.append('\n');
            }
            many.append("B296L").append(i);
        }
        input.setValue(many.toString());
        input.setCursorPosition(many.length());
    }

    private void restoreResponder(ChatScreen chat, EditBox input) {
        try {
            input.setResponder(value -> {
                ChatEmojiUi.onChatEdited(input);
                ChatInputEnhancements.onEdited(chat, input);
            });
        } catch (Throwable ignored) {
            // Best effort: later steps call entrances explicitly.
        }
    }

    private void tickEmojiNoFitClose(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                ChatEmojiUi.setChatInputForTest("plain296");
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                boolean opened = clickEmojiButton(chat, input);
                tickWait = 2;
                require(opened && ChatEmojiUi.isPickerOpenForTest(), "no-fit staging: picker did not open");
                subStep = 2;
            }
            case 2 -> {
                StringBuilder many = new StringBuilder();
                for (int i = 0; i < 40; i++) {
                    if (i > 0) {
                        many.append('\n');
                    }
                    many.append("B296L").append(i);
                }
                ChatEmojiUi.setChatInputForTest(many.toString());
                tickWait = 2;
                subStep = 3;
            }
            case 3 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                check("nofit_edited_closes_picker", res != null
                                && res.pickerState() == EmojiResolution.PickerState.NO_FIT
                                && !ChatEmojiUi.isPickerOpenForTest(),
                        "state=" + (res == null ? "null" : res.pickerState())
                                + " open=" + ChatEmojiUi.isPickerOpenForTest());
                check("nofit_focus_restored_to_main_input", input.isFocused(),
                        "focused=" + input.isFocused());
                // Settle 2 more ticks so the captured frame is rendered after the close
                // auxiliary applied (case 2 already waited 2 ticks; this makes the
                // screenshot state unambiguous).
                tickWait = 2;
                subStep = 35;
            }
            case 35 -> {
                captureScreenshot(client, "emoji-nofit-closed.png");
                recordPass("emoji_nofit_close", "edited entrance NO_FIT -> CLOSE auxiliary + focus restored", now);
                tickWait = 1;
                enter(Phase.EMOJI_SCROLL);
            }
            default -> throw new IllegalStateException("bad emoji-nofit subStep " + subStep);
        }
    }

    private void tickEmojiScroll(Minecraft client, long now) {
        ChatScreen chat = requireChatScreen(client);
        EditBox input = inputOf(chat);
        switch (subStep) {
            case 0 -> {
                ChatEmojiUi.setChatInputForTest("plain296");
                ChatEmojiUi.setSearchQueryForTest("");
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                boolean opened = clickEmojiButton(chat, input);
                tickWait = 2;
                require(opened && ChatEmojiUi.isPickerOpenForTest(), "scroll staging: picker did not open");
                subStep = 2;
            }
            case 2 -> {
                EmojiResolution res = ChatEmojiUi.lastResolutionForTest();
                require(res != null && res.pickerGeometry() != null, "no picker geometry");
                EmojiPickerLayout.Rect panel = res.pickerGeometry().panel();
                double cx = panel.x() + panel.width() / 2.0;
                double cy = panel.y() + panel.height() / 2.0;
                boolean inside = ChatEmojiUi.onMouseScrolled(chat, cx, cy, -1);
                boolean outside = ChatEmojiUi.onMouseScrolled(chat, 2, 2, -1);
                check("scroll_ownership", res.pickerState() == EmojiResolution.PickerState.VALID
                                && inside && !outside,
                        "state=" + res.pickerState() + " inside=" + inside + " outside=" + outside);
                emojiJson.addProperty("pickerVisibleRowsAt640x360", res.pickerVisibleRows());
                // Settle 2 ticks after the scroll entrance before capturing.
                tickWait = 2;
                subStep = 25;
            }
            case 25 -> {
                captureScreenshot(client, "emoji-picker-scroll.png");
                tickWait = 1;
                subStep = 3;
            }
            case 3 -> {
                // Panel-outside click (above the input, VALID): normal close, consumed.
                boolean consumed = ChatEmojiUi.onMouseClicked(chat, input,
                        new MouseButtonEvent(6, 6, new MouseButtonInfo(0, 0)), false);
                tickWait = 2;
                check("outside_click_closes_valid_picker", consumed && !ChatEmojiUi.isPickerOpenForTest(),
                        "consumed=" + consumed + " open=" + ChatEmojiUi.isPickerOpenForTest());
                recordPass("emoji_scroll_ownership", "scroll/click ownership at entrances", now);
                tickWait = 1;
                enter(Phase.EMOJI_DONE);
            }
            default -> throw new IllegalStateException("bad emoji-scroll subStep " + subStep);
        }
    }

    private void tickEmojiDone(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                emojiJson.addProperty("visibilityUnavailableFrameOnly",
                        "NOT_VERIFIED_IN_CLIENT (ChatScreenAccessor present; pure-resolver EmojiResolutionTest covers FRAME_ONLY/closed cases)");
                client.gui.setScreen(null);
                tickWait = 2;
                subStep = 1;
            }
            case 1 -> {
                recordPass("emoji_done", "emoji entrances verified (see emoji object)", now);
                tickWait = 1;
                enter(Phase.HUD_CYCLE);
            }
            default -> throw new IllegalStateException("bad emoji-done subStep " + subStep);
        }
    }

    // --- HUD cycle ---------------------------------------------------------------

    private static final List<String> HUD_ORDER =
            List.of(
                    FuguHudGate.ID_MONEY,
                    FuguHudGate.ID_COMBAT,
                    FuguHudGate.ID_MAP_NAV,
                    FuguHudGate.ID_MINIMAP,
                    FuguHudGate.ID_ONBOARDING_MINI,
                    FuguHudGate.ID_PET_STATUS,
                    FuguHudGate.ID_SLOT_ODDS,
                    FuguHudGate.ID_RAID);

    private static final List<String> HUD_REQUIRED =
            List.of(
                    FuguHudGate.ID_MONEY,
                    FuguHudGate.ID_COMBAT,
                    FuguHudGate.ID_MAP_NAV,
                    FuguHudGate.ID_MINIMAP,
                    FuguHudGate.ID_RAID,
                    FuguHudGate.ID_PET_STATUS,
                    FuguHudGate.ID_ONBOARDING_MINI);

    private long moneySeq = 800_000L;
    private long navGen = 1_000_000L;
    private long hudAllowedBefore;
    private long hudBlockedBefore;

    /**
     * Opens a real in-game UI screen for HUD-gate blocked observation. Verified with javap
     * against minecraft-clientonly-deobf-26.2: {@code Screen.isInGameUi()} defaults to false
     * (so {@code ChatScreen} never reaches HUD elements), while {@code AbstractContainerScreen}
     * overrides it to true. {@code InventoryScreen(player)} therefore runs {@code Hud}'s
     * element rendering (gate included) while its screen is open; {@code ChatScreen} must not
     * be used for blocked screenshots/probes. Close with {@code client.gui.setScreen(null)}.
     */
    private void openInGameUiScreen(Minecraft client) {
        require(client.player != null, "in-game UI screen requires a loaded player");
        client.gui.setScreen(new InventoryScreen(client.player));
    }

    private void tickHudCycle(Minecraft client, long now) {
        if (hudIndex >= HUD_ORDER.size()) {
            tickWait = 1;
            enter(Phase.HUD_LONGOPEN);
            return;
        }
        String id = HUD_ORDER.get(hudIndex);
        HudRecord rec = hudRecords.computeIfAbsent(id, k -> new HudRecord(k, HUD_REQUIRED.contains(k)));
        switch (subStep) {
            case 0 -> {
                // Activate (synthetic only) until the state read reports active.
                boolean active = activateHud(client, id);
                rec.activated = active;
                rec.stateDetail = hudStateDetail(client, id);
                if (!active) {
                    if (++subTicks > 100) {
                        hudStep(id, "hud_" + id + "_activated", false, "state=" + rec.stateDetail);
                        finishHudRecord(client, rec, now);
                        return;
                    }
                    tickWait = 2;
                    return;
                }
                subTicks = 0;
                hudAllowedBefore = FuguHudGate.allowedCountForTest(id);
                tickWait = 6;
                subStep = 1;
            }
            case 1 -> {
                // Re-apply activation while waiting for allowed probe growth (server pushes
                // may overwrite synthetic state between frames).
                activateHud(client, id);
                long allowed = FuguHudGate.allowedCountForTest(id);
                if (allowed <= hudAllowedBefore) {
                    if (++subTicks > 100) {
                        rec.allowedVisibleDelta = allowed - hudAllowedBefore;
                        hudStep(id, "hud_" + id + "_allowed_visible", false,
                                "delta=" + rec.allowedVisibleDelta + " state=" + hudStateDetail(client, id));
                        finishHudRecord(client, rec, now);
                        return;
                    }
                    tickWait = 2;
                    return;
                }
                rec.allowedVisibleDelta = allowed - hudAllowedBefore;
                rec.stateDetail = hudStateDetail(client, id);
                captureScreenshot(client, "hud-" + id + "-visible.png");
                rec.shots.add("screenshots/hud-" + id + "-visible.png");
                tickWait = 3;
                subStep = 2;
            }
            case 2 -> {
                if (hasExternalSuppression(id) && rec.externalBlockedDelta < 0) {
                    long blockedBefore = FuguHudGate.blockedCountForTest(id);
                    setExternalSuppressed(id, true);
                    tickWait = 8;
                    subStep = 20;
                    hudBlockedBefore = blockedBefore;
                    return;
                }
                subStep = 3;
            }
            case 20 -> {
                setExternalSuppressed(id, false);
                rec.externalBlockedDelta = FuguHudGate.blockedCountForTest(id) - hudBlockedBefore;
                check("hud_" + id + "_external_suppressed_blocked", rec.externalBlockedDelta >= 1,
                        "delta=" + rec.externalBlockedDelta);
                tickWait = 4;
                subStep = 3;
            }
            case 3 -> {
                hudBlockedBefore = FuguHudGate.blockedCountForTest(id);
                openInGameUiScreen(client);
                tickWait = 8;
                subStep = 4;
            }
            case 4 -> {
                activateHud(client, id);
                rec.blockedDelta = FuguHudGate.blockedCountForTest(id) - hudBlockedBefore;
                captureScreenshot(client, "hud-" + id + "-blocked.png");
                rec.shots.add("screenshots/hud-" + id + "-blocked.png");
                tickWait = 3;
                subStep = 5;
            }
            case 5 -> {
                client.gui.setScreen(null);
                hudAllowedBefore = FuguHudGate.allowedCountForTest(id);
                tickWait = 8;
                subStep = 6;
            }
            case 6 -> {
                activateHud(client, id);
                rec.allowedRestoredDelta = FuguHudGate.allowedCountForTest(id) - hudAllowedBefore;
                captureScreenshot(client, "hud-" + id + "-restored.png");
                rec.shots.add("screenshots/hud-" + id + "-restored.png");
                tickWait = 3;
                subStep = 7;
            }
            case 7 -> {
                rec.observed = rec.activated
                        && rec.allowedVisibleDelta >= 1
                        && rec.blockedDelta >= 1
                        && rec.allowedRestoredDelta >= 1
                        && rec.shots.size() == 3;
                hudStep(id, "hud_" + id + "_observed", rec.observed,
                        "activated=" + rec.activated + " allowed=" + rec.allowedVisibleDelta
                                + " blocked=" + rec.blockedDelta + " restored=" + rec.allowedRestoredDelta
                                + " shots=" + rec.shots.size() + " state=" + rec.stateDetail);
                recordPass("hud_" + id, "visible->blocked->restored (shots=" + rec.shots.size() + ")", now);
                finishHudRecord(client, rec, now);
            }
            default -> throw new IllegalStateException("bad hud subStep " + subStep);
        }
    }

    /**
     * Records a HUD-cycle result. Required representative HUDs gate the overall pass;
     * non-required HUDs (slot_odds) are recorded as INFO only and never affect pass.
     */
    private void hudStep(String id, String name, boolean ok, String detail) {
        if (HUD_REQUIRED.contains(id)) {
            check(name, ok, detail);
        } else {
            steps.add(new StepResult(name, "INFO", detail + " (non-required; excluded from pass condition)"));
        }
    }

    private void finishHudRecord(Minecraft client, HudRecord rec, long now) {
        if (FuguHudGate.ID_RAID.equals(rec.id)) {
            RaidHudState.get().reset();
        }
        hudIndex++;
        subTicks = 0;
        subStep = 0;
        tickWait = 2;
    }

    private boolean hasExternalSuppression(String id) {
        return FuguHudGate.ID_MINIMAP.equals(id) || FuguHudGate.ID_MAP_NAV.equals(id)
                || FuguHudGate.ID_RAID.equals(id) || FuguHudGate.ID_PET_STATUS.equals(id);
    }

    private void setExternalSuppressed(String id, boolean suppressed) {
        try {
            if (FuguHudGate.ID_MINIMAP.equals(id)) {
                MinimapHudOverlay.setExternalEditorSuppressed(suppressed);
            } else if (FuguHudGate.ID_MAP_NAV.equals(id)) {
                MapNavHudOverlay.setExternalEditorSuppressed(suppressed);
            } else if (FuguHudGate.ID_RAID.equals(id)) {
                RaidHudOverlay.setExternalEditorSuppressed(suppressed);
            } else if (FuguHudGate.ID_PET_STATUS.equals(id)) {
                PetStatusHudOverlay.setExternalEditorSuppressed(suppressed);
            }
        } catch (Throwable ignored) {
            // Probe delta below records the outcome either way.
        }
    }

    private boolean activateHud(Minecraft client, String id) {
        try {
            if (FuguHudGate.ID_MONEY.equals(id)) {
                CompanionHudState state = CompanionHudState.get();
                state.setMoneyEnabled(true);
                state.onNoticeBytes(NoticeS2C.plain("balance_abs", "123456").encode());
                return state.hasMoneyAmount();
            }
            if (FuguHudGate.ID_COMBAT.equals(id)) {
                CombatHudState.get().onState(combatSnapshot(0L), System.currentTimeMillis());
                return CombatHudState.get().isCombatMode();
            }
            if (FuguHudGate.ID_MAP_NAV.equals(id)) {
                return applyNavTarget(client, 30.0);
            }
            if (FuguHudGate.ID_MINIMAP.equals(id)) {
                MapClientSettings.get().setMinimapVisible(true);
                return MapClientSettings.get().minimapVisible();
            }
            if (FuguHudGate.ID_ONBOARDING_MINI.equals(id)) {
                // OnboardingMiniHudOverlay reads the fabric-side controller, not the
                // companion-client state, so both must be fed (Visual QA round: client-only
                // injection left the overlay undrawn at G4).
                OnboardingProtocolCodec.OnboardingSnapshot snap =
                        new OnboardingProtocolCodec.OnboardingSnapshot(
                                false, true, false, false, true, true, true, 0, 0, -1);
                OnboardingClientState.get().applySnapshot(snap);
                OnboardingClientController.get().onSnapshot(OnboardingSnapshotBridge.from(snap));
                return OnboardingClientState.get().isMiniHudVisible();
            }
            if (FuguHudGate.ID_PET_STATUS.equals(id)) {
                PetClientState pet = PetClientState.get();
                pet.setHudLocallyEnabled(true);
                PetHudSnapshot hud = new PetHudSnapshot(true, List.of(
                        new PetHudSnapshot.HudPetEntry(
                                "b296pet1", "B296PET", "WOLF", "BONE", 5, 20.0, 24.0, "FOLLOWING", "DEFENSIVE")));
                pet.onHudBytes(PetProtocolCodec.encodeHudS2C(hud));
                return pet.shouldRenderHud();
            }
            if (FuguHudGate.ID_SLOT_ODDS.equals(id)) {
                CompanionHudState.get().onNoticeBytes(
                        NoticeS2C.plain("slot_odds", "B296 SLOT ODDS").encode());
                return !CompanionHudState.get().slotOddsLines().isEmpty();
            }
            if (FuguHudGate.ID_RAID.equals(id)) {
                RaidHudState.get().onPayloadBytes(RaidHudProtocolCodec.encodeS2C(raidSnapshot()));
                return RaidHudState.get().snapshot().active();
            }
        } catch (Throwable t) {
            return false;
        }
        return false;
    }

    private String hudStateDetail(Minecraft client, String id) {
        try {
            if (FuguHudGate.ID_MONEY.equals(id)) {
                CompanionHudState s = CompanionHudState.get();
                return "hasAmount=" + s.hasMoneyAmount() + " deltaLines=" + s.deltaLines().size();
            }
            if (FuguHudGate.ID_COMBAT.equals(id)) {
                CombatHudState s = CombatHudState.get();
                return "hasState=" + s.hasState() + " combatMode=" + s.isCombatMode()
                        + " cd0=" + s.remainingCdMs(0, System.currentTimeMillis());
            }
            if (FuguHudGate.ID_MAP_NAV.equals(id)) {
                MapClientState s = MapClientState.get();
                return "navigation=" + s.navigation().isPresent();
            }
            if (FuguHudGate.ID_MINIMAP.equals(id)) {
                return "minimapVisible=" + MapClientSettings.get().minimapVisible();
            }
            if (FuguHudGate.ID_ONBOARDING_MINI.equals(id)) {
                return "miniVisible=" + OnboardingClientState.get().isMiniHudVisible();
            }
            if (FuguHudGate.ID_PET_STATUS.equals(id)) {
                PetClientState s = PetClientState.get();
                return "shouldRender=" + s.shouldRenderHud() + " entries=" + s.hudSnapshot().entries().size();
            }
            if (FuguHudGate.ID_SLOT_ODDS.equals(id)) {
                return "oddsLines=" + CompanionHudState.get().slotOddsLines().size();
            }
            if (FuguHudGate.ID_RAID.equals(id)) {
                return "active=" + RaidHudState.get().snapshot().active();
            }
        } catch (Throwable t) {
            return "state-read-failed";
        }
        return "";
    }

    private CombatStateSnapshot combatSnapshot(long slot0CdMs) {
        List<CombatStateSnapshot.SkillSlotState> slots = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            slots.add(new CombatStateSnapshot.SkillSlotState(
                    i, "b296skill" + i, "B296SKILL" + i, false, 1, "COMMON", "FIRE", 0,
                    i == 0 ? slot0CdMs : 0L, i == 0 ? Math.max(slot0CdMs, 1L) : 0L, false, slot0CdMs == 0L));
        }
        return new CombatStateSnapshot(
                2, "TESTJOB", "TESTJOB", "", "COMBAT",
                50, 100, 0, 0L, 0L, 0, 0, 0L, 0L, 0L,
                slots, 0, 0,
                CombatStateSnapshot.CombatStatsSnapshot.EMPTY,
                CombatStateSnapshot.DummySnapshot.EMPTY,
                "");
    }

    private RaidHudSnapshot raidSnapshot() {
        return new RaidHudSnapshot(
                true, 1, "B296", 600, 600, 1, 1, "B296", "B296", 1000L, 1, 1, 0, "",
                RaidHudSnapshot.EXTRACT_NONE, 0, 0, false, false, "", 0.0, 0.0, 0,
                false, 0, List.of(), 1, 1, 0, 0, List.of());
    }

    private boolean applyNavTarget(Minecraft client, double dxEast) {
        if (client.player == null || client.level == null) {
            return false;
        }
        String world = client.level.dimension().identifier().toString();
        MapStateCodec.NavEntry nav = new MapStateCodec.NavEntry(
                "PIN", world,
                client.player.getX() + dxEast, client.player.getY(), client.player.getZ(), true);
        MapStateCodec.Frame frame = new MapStateCodec.Frame(
                MapStateCodec.StateOp.NAV_STATE, ++navGen, 0, 0, MapStateCodec.navStatePayload(nav));
        return MapClientState.get().applyStateFrame(frame)
                && MapClientState.get().navigation().isPresent();
    }

    // --- Long-open (25s) screen hold --------------------------------------------

    private void tickHudLongOpen(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                // Seed money baseline then open a screen for 25s.
                CompanionHudState.get().onStateBytes(new StateS2C(
                                ++moneySeq, 20.0, 10.0, CompanionHudContracts.CURRENCY_ID,
                                123_456L, CompanionHudContracts.AMOUNT_CONTRACT_VERSION,
                                CompanionHudContracts.DISPLAY_METADATA_VERSION)
                        .encode());
                activateHud(client, FuguHudGate.ID_COMBAT);
                applyNavTarget(client, 30.0);
                openInGameUiScreen(client);
                hudLongOpenStartMs = System.currentTimeMillis();
                tickWait = 10;
                subStep = 1;
            }
            case 1 -> {
                long elapsed = System.currentTimeMillis() - hudLongOpenStartMs;
                if (!hudLongOpenInjected && elapsed >= 1_000L) {
                    // Jackpot delta (20s line), combat CD ready transition, map arrival: all
                    // while the gate is blocked by the open screen.
                    CompanionHudState.get().onStateBytes(new StateS2C(
                                    ++moneySeq, 20.0, 10.0, CompanionHudContracts.CURRENCY_ID,
                                    2_123_456L, CompanionHudContracts.AMOUNT_CONTRACT_VERSION,
                                    CompanionHudContracts.DISPLAY_METADATA_VERSION)
                            .encode());
                    CombatHudState.get().onState(combatSnapshot(3_000L), System.currentTimeMillis());
                    applyNavTarget(client, 0.0);
                    hudLongOpenInjected = true;
                }
                if (elapsed < 25_000L) {
                    if (client.gui.screen() == null) {
                        openInGameUiScreen(client);
                    }
                    tickWait = 5;
                    return;
                }
                client.gui.setScreen(null);
                tickWait = 40;
                subStep = 2;
            }
            case 2 -> {
                boolean magic = CompanionHudState.get().deltaLines().isEmpty();
                boolean combatReady = CombatHudState.get().remainingCdMs(0, System.currentTimeMillis()) == 0L;
                boolean noToast = MapClientState.get().toastMessage().isEmpty();
                hudLongOpenOk = hudLongOpenInjected && magic && combatReady && noToast;
                hudLongOpenDetail = "moneyLinesEmpty=" + magic + " combatCd0=" + combatReady
                        + " mapNavToastEmpty=" + noToast;
                check("hud_longopen_25s_no_refire", hudLongOpenOk, hudLongOpenDetail);
                captureScreenshot(client, "hud-longopen-restored.png");
                recordPass("hud_longopen", hudLongOpenDetail, now);
                tickWait = 3;
                subStep = 3;
            }
            case 3 -> {
                tickWait = 1;
                enter(Phase.HUD_EXTRAS);
            }
            default -> throw new IllegalStateException("bad longopen subStep " + subStep);
        }
    }

    private void tickHudExtras(Minecraft client, long now) {
        switch (subStep) {
            case 0 -> {
                // PD15-02: Hud.extractRenderState returns immediately when the HUD is hidden
                // and no screen is open, so the gate is never reached on the plain game
                // screen. The F1 blocked delta is therefore observed with the HUD hidden
                // AND an in-game screen open (composite attribution, recorded as
                // blockedAttribution=hidden+InventoryScreen). All probe reads happen in
                // later subSteps after renders, never in the toggle's own invocation.
                if (client.gui.screen() != null) {
                    client.gui.setScreen(null);
                    tickWait = 3;
                    return;
                }
                activateHud(client, FuguHudGate.ID_MONEY);
                if (client.gui.hud == null) {
                    tickWait = 2;
                    return;
                }
                if (client.gui.hud.isHidden()) {
                    // Already hidden: capture the baseline and proceed to the blocked phase.
                    f1BlockedBefore = FuguHudGate.blockedCountForTest(FuguHudGate.ID_MONEY);
                    subStep = 1;
                    return;
                }
                f1BlockedBefore = FuguHudGate.blockedCountForTest(FuguHudGate.ID_MONEY);
                client.gui.hud.toggle();
                tickWait = 8;
                subStep = 1;
            }
            case 1 -> {
                openInGameUiScreen(client);
                tickWait = 8;
                subStep = 2;
            }
            case 2 -> {
                f1BlockedSeen = FuguHudGate.blockedCountForTest(FuguHudGate.ID_MONEY) > f1BlockedBefore;
                client.gui.setScreen(null);
                tickWait = 3;
                subStep = 3;
            }
            case 3 -> {
                f1AllowedBefore = FuguHudGate.allowedCountForTest(FuguHudGate.ID_MONEY);
                if (client.gui.hud != null && client.gui.hud.isHidden()) {
                    client.gui.hud.toggle();
                }
                tickWait = 8;
                subStep = 4;
            }
            case 4 -> {
                boolean visible = client.gui.hud != null && !client.gui.hud.isHidden();
                f1Ok = f1BlockedSeen && visible && client.gui.screen() == null
                        && FuguHudGate.allowedCountForTest(FuguHudGate.ID_MONEY) > f1AllowedBefore;
                check("hud_f1_internal_toggle", f1Ok,
                        "blockedWhileHidden=" + f1BlockedSeen + " hudVisible=" + visible
                                + " method=internal_toggle attribution=hidden+InventoryScreen");
                recordPass("hud_f1", "internal toggle only; real F1 key NOT verified", now);
                subStep = 5;
            }
            case 5 -> {
                // CombatStudio dedicated branch: with a screen open, studio allowance depends
                // only on hud.isHidden() and must stay true.
                openInGameUiScreen(client);
                tickWait = 3;
                subStep = 6;
            }
            case 6 -> {
                boolean hidden = client.gui.hud != null && client.gui.hud.isHidden();
                studioBranchOk = !hidden && FuguHudGate.studioAllowLiveHud(client);
                check("hud_combat_studio_branch", studioBranchOk,
                        "studioAllowWhileScreenOpen=" + studioBranchOk + " hudHidden=" + hidden);
                client.gui.setScreen(null);
                tickWait = 3;
                subStep = 7;
            }
            case 7 -> {
                finalizeHudJson(client);
                recordPass("hud_extras", "F1(internal)/studio/external-suppression summaries recorded", now);
                tickWait = 1;
                enter(Phase.FINISH);
            }
            default -> throw new IllegalStateException("bad hud-extras subStep " + subStep);
        }
    }

    private void finalizeHudJson(Minecraft client) {
        JsonArray required = new JsonArray();
        for (String id : HUD_REQUIRED) {
            HudRecord rec = hudRecords.get(id);
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("required", true);
            o.addProperty("observed", rec != null && rec.observed);
            o.addProperty("activated", rec != null && rec.activated);
            o.addProperty("stateDetail", rec == null ? "" : rec.stateDetail);
            JsonObject probe = new JsonObject();
            probe.addProperty("allowedVisibleDelta", rec == null ? -1 : rec.allowedVisibleDelta);
            probe.addProperty("blockedDelta", rec == null ? -1 : rec.blockedDelta);
            probe.addProperty("allowedRestoredDelta", rec == null ? -1 : rec.allowedRestoredDelta);
            probe.addProperty("externalSuppressedBlockedDelta", rec == null ? -1 : rec.externalBlockedDelta);
            o.add("probe", probe);
            JsonArray shots = new JsonArray();
            if (rec != null) {
                rec.shots.forEach(shots::add);
            }
            o.add("screenshots", shots);
            required.add(o);
        }
        hudJson.add("required7", required);

        JsonArray others = new JsonArray();
        String[][] na = {
            {FuguHudGate.ID_LIFE, "FLH1 client state not injected (no bot-scope activation applied)"},
            {FuguHudGate.ID_ASHVALD_BOSS, "boss sample not injected (no bot-scope activation applied)"},
            {FuguHudGate.ID_MARKET_NEWS_TOAST, "market toast not injected; toast window is transient"},
            {FuguHudGate.ID_ONBOARDING_TOAST, "first-action toast window not triggered"},
            {FuguHudGate.ID_PET_PETTING, "petting hold not performed"},
            {FuguHudGate.ID_COMBAT_STUDIO, "no cutin/badge/flash content; dedicated branch read verified separately"},
            {FuguHudGate.ID_JUKEBOX, "no playback session/toast injected"},
        };
        for (String[] pair : na) {
            JsonObject o = new JsonObject();
            o.addProperty("id", pair[0]);
            o.addProperty("required", false);
            o.addProperty("observed", false);
            o.addProperty("naReason", pair[1]);
            others.add(o);
        }
        // Slot odds was cycled like the required seven.
        HudRecord slotOdds = hudRecords.get(FuguHudGate.ID_SLOT_ODDS);
        JsonObject so = new JsonObject();
        so.addProperty("id", FuguHudGate.ID_SLOT_ODDS);
        so.addProperty("required", false);
        so.addProperty("observed", slotOdds != null && slotOdds.observed);
        so.addProperty("stateDetail", slotOdds == null ? "" : slotOdds.stateDetail);
        JsonArray soShots = new JsonArray();
        if (slotOdds != null) {
            slotOdds.shots.forEach(soShots::add);
        }
        so.add("screenshots", soShots);
        others.add(so);
        hudJson.add("others8", others);

        JsonObject f1 = new JsonObject();
        f1.addProperty("method", "internal_toggle");
        f1.addProperty("realKeyVerified", false);
        f1.addProperty("blockedWhileHidden", f1BlockedSeen);
        f1.addProperty("blockedAttribution", "hidden+InventoryScreen");
        f1.addProperty("ok", f1Ok);
        hudJson.add("f1", f1);

        JsonObject studio = new JsonObject();
        studio.addProperty("branch", "!hud.isHidden() only");
        studio.addProperty("allowWhileScreenOpen", studioBranchOk);
        hudJson.add("combatStudio", studio);

        JsonObject longOpen = new JsonObject();
        longOpen.addProperty("holdMs", 25_000);
        longOpen.addProperty("ok", hudLongOpenOk);
        longOpen.addProperty("detail", hudLongOpenDetail);
        hudJson.add("longOpen25s", longOpen);

        JsonObject probesFinal = new JsonObject();
        Map<String, FuguHudGate.ProbeCounts> snapshot = FuguHudGate.snapshotProbesForTest();
        List<String> allIds = List.of(
                FuguHudGate.ID_MONEY, FuguHudGate.ID_SLOT_ODDS, FuguHudGate.ID_COMBAT, FuguHudGate.ID_LIFE,
                FuguHudGate.ID_RAID, FuguHudGate.ID_ASHVALD_BOSS, FuguHudGate.ID_MARKET_NEWS_TOAST,
                FuguHudGate.ID_ONBOARDING_MINI, FuguHudGate.ID_ONBOARDING_TOAST, FuguHudGate.ID_PET_STATUS,
                FuguHudGate.ID_PET_PETTING, FuguHudGate.ID_COMBAT_STUDIO, FuguHudGate.ID_JUKEBOX,
                FuguHudGate.ID_MINIMAP, FuguHudGate.ID_MAP_NAV);
        for (String id : allIds) {
            FuguHudGate.ProbeCounts counts = snapshot.get(id);
            JsonObject c = new JsonObject();
            c.addProperty("allowed", counts == null ? 0L : counts.allowed());
            c.addProperty("blocked", counts == null ? 0L : counts.blocked());
            probesFinal.add(id, c);
        }
        hudJson.add("probesFinal", probesFinal);
        hudJson.addProperty("probeNote", "gate decisions only; not a draw/sound/input proof (screenshots + state reads are the draw evidence)");
    }

    // --- Finish --------------------------------------------------------------------

    private void tickFinish(Minecraft client, long now) throws IOException {
        // Restore window best-effort, stop probes, clear any synthetic HUD state.
        try {
            Window window = client.getWindow();
            if (window != null && initialPhysicalW > 0) {
                if (initialGuiScale > 0) {
                    window.setGuiScale(initialGuiScale);
                }
                window.setWindowed(initialPhysicalW, initialPhysicalH);
            }
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            FuguHudGate.setProbeEnabledForTest(false);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            RaidHudState.get().reset();
        } catch (Throwable ignored) {
            // best effort
        }
        boolean required7Observed = HUD_REQUIRED.stream()
                .allMatch(id -> {
                    HudRecord r = hudRecords.get(id);
                    return r != null && r.observed;
                });
        check("hud_required7_all_observed", required7Observed, "required7Observed=" + required7Observed);
        // PA13-01: judge counters from the values finalized in V_TERMINATE before
        // clearTestPortsForTest() reset the publish counter. Recomputing here (after the
        // clear) would compare 0 against the cumulative fake invoke count and always fail.
        boolean voiceCountersOk = countersFinalized
                && savedCreatedCount == 0L
                && savedPublishAttempts - savedFakeInvokes == 0L;
        check("voice_counters_final", voiceCountersOk,
                "created=" + savedCreatedCount + " publishAttempts=" + savedPublishAttempts
                        + " fakeInvokes=" + savedFakeInvokes + " finalized=" + countersFinalized);

        boolean pass = checks.values().stream().allMatch(Boolean::booleanValue)
                && moduleAuditPassed
                && fuguErrors == 0
                && required7Observed;
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    // --- Report ----------------------------------------------------------------------

    private void writeReport(boolean pass, long now) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("scenario", scenario);
        root.addProperty("runId", runId);
        root.addProperty("pass", pass);
        root.addProperty("hardTimeoutMs", HARD_TIMEOUT_MS);
        root.addProperty("startedAt", Instant.ofEpochMilli(startedAtMs).toString());
        root.addProperty("finishedAt", Instant.ofEpochMilli(now).toString());
        root.addProperty("gameDirSlot", gameDirSlot);
        root.addProperty("candidateSource", candidateSource);
        root.addProperty("candidateManifestUsed", candidateManifestUsed);
        root.add("moduleAudit", moduleAuditJson);
        root.add("config", configJson);
        root.addProperty("fuguErrors", fuguErrors);
        JsonArray stepsArr = new JsonArray();
        for (StepResult step : steps) {
            JsonObject s = new JsonObject();
            s.addProperty("name", step.name());
            s.addProperty("status", step.status());
            s.addProperty("detail", step.detail());
            stepsArr.add(s);
        }
        root.add("steps", stepsArr);
        JsonArray failuresArr = new JsonArray();
        failures.forEach(failuresArr::add);
        root.add("failures", failuresArr);
        JsonArray shotsArr = new JsonArray();
        for (ScreenshotRecord shot : screenshots) {
            JsonObject s = new JsonObject();
            s.addProperty("name", shot.name());
            s.addProperty("file", shot.file());
            s.addProperty("bytes", shot.bytes());
            shotsArr.add(s);
        }
        root.add("screenshots", shotsArr);
        root.add("dimensions", dimensionsJson);
        finalizeVoiceJson();
        root.add("voice", voiceJson);
        root.add("emoji", emojiJson);
        root.add("hud", hudJson);

        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        String json = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root);
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report.json to {} (pass={})", dir.resolve("report.json"), pass);
    }

    private void finalizeVoiceJson() {
        voiceJson.addProperty("hardTimeoutMs", HARD_TIMEOUT_MS);
        voiceJson.addProperty("sentReachableOnlyViaFakePort", true);
        voiceJson.addProperty("productionGateOk", productionGateOk);
        voiceJson.addProperty("sawSendRecheckingInsideQuery", fakeSend.sawRecheckingDuringQuery);
        // PA13-01/PA14 P2: report the pre-clear finalized counters, not post-clear reads.
        // failAndStop snapshots them before clearing, so this branch is normally taken;
        // the else branch (early failure before any snapshot) records notFinalized.
        voiceJson.addProperty("countersFinalized", countersFinalized);
        if (countersFinalized) {
            voiceJson.addProperty("mediaUploadClientCreatedAtFinish", savedCreatedCount);
            voiceJson.addProperty("publishAttemptsAtFinish", savedPublishAttempts);
            voiceJson.addProperty("fakePublishInvokesAtFinish", savedFakeInvokes);
        } else {
            voiceJson.addProperty("countersNote", "notFinalized: failure before counter snapshot");
            voiceJson.addProperty("mediaUploadClientCreatedAtFinish", MediaUploadClient.createdCountForTest());
            try {
                voiceJson.addProperty("publishAttemptsAtFinish", ChatVoiceUi.publishAttemptsForTest());
            } catch (Throwable ignored) {
                // keep prior values
            }
            voiceJson.addProperty("fakePublishInvokesAtFinish", fakeSend.publishInvokeCount);
        }
        // PA13-03: production-gate evidence scope, explicitly not a direct query call.
        JsonObject gate = new JsonObject();
        gate.addProperty("productionPortSelected", prodGatePortSelected);
        gate.addProperty("modelGateUnknownForced", prodGateModelUnknownForced);
        gate.addProperty("productionQueryDirectCallVerified", false);
        gate.addProperty("constraint",
                "production query entry point is private; verified via production port selection "
                        + "+ model gate + unit tests; no real upload/send executed");
        voiceJson.add("productionGate", gate);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        // PA14 P2: snapshot counters BEFORE clearTestPortsForTest() resets the publish
        // counter, so the report never recomputes a post-clear value as if it were final.
        if (!countersFinalized) {
            try {
                savedPublishAttempts = ChatVoiceUi.publishAttemptsForTest();
            } catch (Throwable ignored) {
                savedPublishAttempts = -1L;
            }
            savedFakeInvokes = fakeSend.publishInvokeCount;
            try {
                savedCreatedCount = MediaUploadClient.createdCountForTest();
            } catch (Throwable ignored) {
                savedCreatedCount = -1L;
            }
            countersFinalized = true;
        }
        try {
            ChatVoiceUi.clearTestPortsForTest();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            FuguHudGate.setProbeEnabledForTest(false);
        } catch (Throwable ignored) {
            // best effort
        }
        closeCurrentScreen(client);
        try {
            finalizeHudJson(client);
        } catch (Throwable ignored) {
            // report still written below with whatever hud data exists
        }
        steps.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg));
        failures.add("phase:" + phase.name() + " " + msg);
        try {
            writeReport(false, now);
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    // --- Module audit (candidate vs actual) ------------------------------------------

    private record ModuleSpec(String module, String representativeClass, String fabricModId) {}

    private static final List<ModuleSpec> MODULE_SPECS =
            List.of(
                    new ModuleSpec("fugu-companion", "dev.fugu.companion.fabric.client.FuguCompanionClient", "fugu-companion"),
                    new ModuleSpec("fugu-client-bot", "dev.fugu.companion.bot.FuguClientBotMod", "fugu-client-bot"),
                    new ModuleSpec("fugu-companion-client", "dev.fugu.companion.client.voice.VoiceMessageScreenModel", null),
                    new ModuleSpec("fugu-companion-bridge", "dev.fugu.companion.protocol.StateS2C", null),
                    new ModuleSpec("fugu-contracts", "dev.fugu.contracts.codec.Sha256", null),
                    new ModuleSpec("fugu-core-api", "dev.fugu.api.tab.TabState", null),
                    new ModuleSpec("fugu-map-core", "dev.fugu.map.core.protocol.MapStateCodec", null),
                    new ModuleSpec("fugu-jukebox-core", "dev.fugu.jukebox.core.protocol.JukeboxProtocol", null),
                    new ModuleSpec("fugu-life-core", "dev.fugu.life.core.LifeXpCurve", null),
                    new ModuleSpec("fugu-tv-core", "dev.fugu.tv.core.protocol.TvProtocolCodec", null));

    private static final List<String> MODULE_STRICT_MATCH =
            List.of("fugu-companion", "fugu-client-bot", "fugu-companion-client");

    private record OriginInfo(String pathHash, String sha256, String kind, String label) {}

    private JsonObject buildModuleAudit(Minecraft client) {
        JsonObject audit = new JsonObject();
        Map<String, JsonObject> candidateByPathHash = new HashMap<>();
        List<JsonObject> candidateEntries = new ArrayList<>();
        String manifestPath = System.getenv("FUGU_BOT_CANDIDATE_MANIFEST");
        boolean manifestOk = false;
        if (manifestPath != null && !manifestPath.isBlank()) {
            try {
                String text = Files.readString(Path.of(manifestPath.trim()), StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(text).getAsJsonObject();
                JsonArray entries = root.has("entries") && root.get("entries").isJsonArray()
                        ? root.getAsJsonArray("entries")
                        : new JsonArray();
                for (JsonElement el : entries) {
                    if (el.isJsonObject()) {
                        JsonObject entry = el.getAsJsonObject();
                        candidateEntries.add(entry);
                        if (entry.has("pathHash")) {
                            candidateByPathHash.put(entry.get("pathHash").getAsString(), entry);
                        }
                    }
                }
                manifestOk = true;
            } catch (Throwable t) {
                manifestOk = false;
            }
        }
        candidateManifestUsed = manifestOk;
        candidateSource = manifestOk ? "independent" : "fallback";

        JsonArray modules = new JsonArray();
        boolean allPassed = manifestOk;
        ClassLoader loader = UiOverlapWave1BotScenario.class.getClassLoader();
        for (ModuleSpec spec : MODULE_SPECS) {
            JsonObject moduleObj = new JsonObject();
            moduleObj.addProperty("module", spec.module());
            List<OriginInfo> actuals = actualOrigins(spec, loader);
            String status;
            String reason;
            boolean modulePassed;
            if (actuals.isEmpty()) {
                status = "not_loaded";
                boolean candidateHasEntry = candidateEntries.stream().anyMatch(e ->
                        e.has("label") && e.get("label").getAsString().toLowerCase(Locale.ROOT)
                                .contains(spec.module().toLowerCase(Locale.ROOT)));
                if (MODULE_STRICT_MATCH.contains(spec.module()) || candidateHasEntry) {
                    modulePassed = false;
                    reason = "not loaded but a candidate entry exists (strict match required)";
                } else {
                    modulePassed = manifestOk;
                    reason = "not loaded; no candidate entry identified for this module";
                }
            } else {
                boolean mismatch = false;
                StringBuilder why = new StringBuilder();
                for (OriginInfo actual : actuals) {
                    JsonObject cand = candidateByPathHash.get(actual.pathHash());
                    if (cand == null) {
                        mismatch = true;
                        why.append("actual origin absent from candidate manifest; ");
                    } else if (!actual.sha256().equals(optString(cand, "sha256"))) {
                        mismatch = true;
                        why.append("sha256 differs for same pathHash; ");
                    }
                }
                if (mismatch) {
                    status = "mismatch";
                    modulePassed = false;
                    reason = why.toString().trim();
                } else {
                    status = "match";
                    modulePassed = manifestOk;
                    reason = "all actual origins present in candidate with equal sha256";
                }
            }
            moduleObj.addProperty("status", status);
            moduleObj.addProperty("reason", reason);
            JsonArray candArr = new JsonArray();
            if (!actuals.isEmpty()) {
                for (OriginInfo actual : actuals) {
                    JsonObject cand = candidateByPathHash.get(actual.pathHash());
                    if (cand != null) {
                        candArr.add(sanitizedCandidate(cand));
                    }
                }
            } else {
                for (JsonObject e : candidateEntries) {
                    if (e.has("label") && e.get("label").getAsString().toLowerCase(Locale.ROOT)
                            .contains(spec.module().toLowerCase(Locale.ROOT))) {
                        candArr.add(sanitizedCandidate(e));
                    }
                }
            }
            moduleObj.add("candidate", candArr);
            JsonArray actualArr = new JsonArray();
            for (OriginInfo actual : actuals) {
                JsonObject o = new JsonObject();
                o.addProperty("pathHash", actual.pathHash());
                o.addProperty("sha256", actual.sha256());
                o.addProperty("kind", actual.kind());
                o.addProperty("label", actual.label());
                actualArr.add(o);
            }
            moduleObj.add("actual", actualArr);
            modules.add(moduleObj);
            if (!modulePassed) {
                allPassed = false;
            }
        }
        audit.addProperty("passed", allPassed && manifestOk);
        audit.addProperty("candidateSource", candidateSource);
        audit.addProperty("candidateManifestUsed", candidateManifestUsed);
        audit.addProperty("candidateEntryCount", candidateEntries.size());
        audit.add("modules", modules);
        moduleAuditPassed = allPassed && manifestOk;
        check("module_audit_passed", moduleAuditPassed,
                "candidateSource=" + candidateSource + " passed=" + moduleAuditPassed);
        return audit;
    }

    private List<OriginInfo> actualOrigins(ModuleSpec spec, ClassLoader loader) {
        List<Path> paths = new ArrayList<>();
        try {
            if (spec.fabricModId() != null) {
                FabricLoader.getInstance().getModContainer(spec.fabricModId()).ifPresent(container -> {
                    try {
                        paths.addAll(container.getOrigin().getPaths());
                    } catch (Throwable ignored) {
                        // fall through to CodeSource below
                    }
                });
            }
        } catch (Throwable ignored) {
            // fall through
        }
        if (paths.isEmpty()) {
            try {
                Class<?> clazz = Class.forName(spec.representativeClass(), false, loader);
                ProtectionDomain pd = clazz.getProtectionDomain();
                CodeSource cs = pd == null ? null : pd.getCodeSource();
                Path fromCodeSource = cs == null ? null : codeSourcePath(cs);
                if (fromCodeSource != null) {
                    paths.add(fromCodeSource);
                }
            } catch (Throwable ignored) {
                // not loaded
            }
        }
        if (paths.isEmpty()) {
            Path fromClasspath = findOnClasspath(spec.representativeClass());
            if (fromClasspath != null) {
                paths.add(fromClasspath);
            }
        }
        List<OriginInfo> out = new ArrayList<>();
        for (Path path : paths) {
            try {
                if (!Files.exists(path)) {
                    continue;
                }
                String kind = Files.isDirectory(path) ? "dir"
                        : path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar") ? "jar" : "file";
                String sha = kind.equals("dir") ? directorySha256(path) : fileSha256(path);
                out.add(new OriginInfo(pathHashOf(path), sha, kind, relativeLabel(path)));
            } catch (Throwable ignored) {
                // skip unreadable origin; status handling treats missing as not_loaded/mismatch
            }
        }
        return out;
    }

    private static Path codeSourcePath(CodeSource cs) {
        try {
            java.net.URL location = cs.getLocation();
            if (location == null) {
                return null;
            }
            URI uri = location.toURI();
            if ("jar".equals(uri.getScheme())) {
                String raw = uri.toString();
                int bang = raw.indexOf("!/");
                String outer = bang >= 0 ? raw.substring(4, bang) : raw.substring(4);
                return Path.of(URI.create(outer));
            }
            return Path.of(uri);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Path findOnClasspath(String className) {
        String classPath = className.replace('.', '/') + ".class";
        String cp = System.getProperty("java.class.path", "");
        for (String entry : cp.split(java.io.File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            try {
                Path base = Path.of(entry);
                if (Files.isDirectory(base)) {
                    Path candidate = base.resolve(classPath);
                    if (Files.exists(candidate)) {
                        return base;
                    }
                } else if (Files.isRegularFile(base)) {
                    try (java.util.jar.JarFile jar = new java.util.jar.JarFile(base.toFile())) {
                        if (jar.getJarEntry(classPath) != null) {
                            return base;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // try next entry
            }
        }
        return null;
    }

    private static String optString(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString() : "";
    }

    /** Copy a candidate entry for the report, keeping only the trailing label segments. */
    private static JsonObject sanitizedCandidate(JsonObject entry) {
        JsonObject copy = new JsonObject();
        copy.addProperty("pathHash", optString(entry, "pathHash"));
        copy.addProperty("sha256", optString(entry, "sha256"));
        copy.addProperty("kind", optString(entry, "kind"));
        String label = optString(entry, "label").replace('\\', '/');
        String[] segments = label.split("/");
        StringBuilder tail = new StringBuilder();
        for (int i = Math.max(0, segments.length - 3); i < segments.length; i++) {
            if (tail.length() > 0) {
                tail.append('/');
            }
            tail.append(segments[i]);
        }
        copy.addProperty("label", tail.toString());
        return copy;
    }

    private static String pathHashOf(Path path) throws Exception {
        String normalized = path.toAbsolutePath().normalize().toString()
                .replace('\\', '/').toLowerCase(Locale.ROOT);
        return sha256Hex(normalized.getBytes(StandardCharsets.UTF_8));
    }

    private static String fileSha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int read;
            while ((read = in.read(buf)) >= 0) {
                if (read > 0) {
                    md.update(buf, 0, read);
                }
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static String directorySha256(Path dir) throws Exception {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile).forEach(files::add);
        }
        List<String> relPaths = new ArrayList<>();
        Map<String, Path> byRel = new HashMap<>();
        for (Path file : files) {
            String rel = dir.relativize(file).toString().replace('\\', '/');
            relPaths.add(rel);
            byRel.put(rel, file);
        }
        relPaths.sort(Comparator.naturalOrder());
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (String rel : relPaths) {
            String fileHash = fileSha256(byRel.get(rel));
            md.update((rel + "\n" + fileHash + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static String relativeLabel(Path path) {
        Path normalized = path.toAbsolutePath().normalize();
        int count = normalized.getNameCount();
        int from = Math.max(0, count - 3);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < count; i++) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(normalized.getName(i).toString());
        }
        return sb.toString();
    }

    // --- Config -----------------------------------------------------------------------

    private JsonObject buildConfigJson(Minecraft client) {
        JsonObject config = new JsonObject();
        Window window = client.getWindow();
        config.addProperty("guiScale", window == null ? -1 : window.getGuiScale());
        config.addProperty("logicalWidth", window == null ? -1 : window.getGuiScaledWidth());
        config.addProperty("logicalHeight", window == null ? -1 : window.getGuiScaledHeight());
        config.addProperty("physicalWidth", window == null ? -1 : window.getScreenWidth());
        config.addProperty("physicalHeight", window == null ? -1 : window.getScreenHeight());
        String companionVersion = "unknown";
        try {
            companionVersion = FabricLoader.getInstance().getModContainer("fugu-companion")
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        } catch (Throwable ignored) {
            companionVersion = "unknown";
        }
        config.addProperty("companionVersion", companionVersion);
        JsonObject options = new JsonObject();
        try {
            Path optionsPath = client.gameDirectory.toPath().resolve("options.txt");
            if (Files.isRegularFile(optionsPath)) {
                for (String line : Files.readAllLines(optionsPath, StandardCharsets.UTF_8)) {
                    int sep = line.indexOf(':');
                    if (sep <= 0) {
                        continue;
                    }
                    String key = line.substring(0, sep).trim();
                    String value = line.substring(sep + 1).trim();
                    if (key.equals("guiScale") || key.equals("renderDistance")
                            || key.equals("simulationDistance") || key.equals("lang")
                            || key.equals("overrideWidth") || key.equals("overrideHeight")) {
                        options.addProperty(key, value);
                    } else if (key.equals("resourcePacks")) {
                        List<String> names = new ArrayList<>();
                        for (String token : value.split(",")) {
                            String t = token.trim();
                            if (!t.isEmpty() && t.length() <= 80 && !t.contains("/") && !t.contains("\\")) {
                                names.add(t);
                            }
                        }
                        JsonArray arr = new JsonArray();
                        names.forEach(arr::add);
                        options.add("resourcePacks", arr);
                    }
                }
            }
        } catch (Throwable ignored) {
            // options are best-effort context; PS owns the canonical settings summary
        }
        config.add("optionsTxt", options);
        return config;
    }

    // --- Shared helpers ------------------------------------------------------------------

    private void recordPass(String name, String detail, long now) {
        steps.add(new StepResult(name, "PASS", detail));
    }

    private void check(String name, boolean ok, String detail) {
        checks.put(name, ok);
        steps.add(new StepResult(name, ok ? "PASS" : "FAIL", detail));
        if (!ok) {
            failures.add(name + ": " + detail);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    private VoiceMessageScreen requireVoiceScreen(Minecraft client) {
        if (client.gui.screen() instanceof VoiceMessageScreen voice) {
            return voice;
        }
        throw new IllegalStateException("VoiceMessageScreen is not open (screen="
                + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()) + ")");
    }

    private ChatScreen requireChatScreen(Minecraft client) {
        if (client.gui.screen() instanceof ChatScreen chat) {
            return chat;
        }
        throw new IllegalStateException("ChatScreen is not open (screen="
                + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()) + ")");
    }

    private VoiceMessageScreenModel.State currentVoiceState() {
        return ChatVoiceUi.currentStateForTest();
    }

    private void setDraft(ChatScreen chat) {
        // PD15-03: EditBox.insertText strips '\n', so DRAFT_TEXT must be installed through
        // the raw accessor setter (which keeps the newline) followed by onValueChange so
        // the vanilla responder runs with the final cursor/highlight. This mirrors the
        // production restore path in ChatVoiceUi.
        EditBox input = inputOf(chat);
        MultilineChatAccessor accessor = (MultilineChatAccessor) (Object) input;
        accessor.fugu$setValue(DRAFT_TEXT);
        input.setCursorPosition(DRAFT_CURSOR);
        input.setHighlightPos(DRAFT_HIGHLIGHT);
        accessor.fugu$onValueChange(DRAFT_TEXT);
        ChatInputEnhancements.syncLayout(chat, input);
        ChatEmojiUi.onChatEdited(input);
    }

    private void openVoiceFromChat(Minecraft client, ChatScreen chat) {
        EmojiPickerLayout.Rect btn = VoiceUiLayout.voiceButtonRect(chat.width, chat.height);
        require(btn.width() > 0 && btn.height() > 0, "voice button invisible at " + chat.width + "x" + chat.height);
        boolean consumed = chat.mouseClicked(
                new MouseButtonEvent(btn.x() + btn.width() / 2.0, btn.y() + btn.height() / 2.0, new MouseButtonInfo(0, 0)),
                false);
        require(consumed, "voice button click not consumed");
        require(client.gui.screen() instanceof VoiceMessageScreen,
                "voice screen did not open (screen=" + client.gui.screen() + ")");
    }

    /**
     * Starts a fake recording (immediate encode). The matching {@link #finishRecordingToPreview}
     * must run on a later tick: {@code VoiceMessageScreen.lastLayout} only refreshes on the
     * next render, so clicking STOP in the same tick would read the stale IDLE layout.
     */
    private void beginRecordingToPreview(Minecraft client) {
        VoiceMessageScreen voice = requireVoiceScreen(client);
        fakeRecorder.holdEncode = false;
        fakeRecorder.encodeResult = FakeRecorder.okEncode();
        clickElement(voice, VoiceMessageScreenLayout.Element.START_RECORDING);
    }

    private void finishRecordingToPreview(Minecraft client) {
        require(currentVoiceState() == VoiceMessageScreenModel.State.RECORDING
                        || currentVoiceState() == VoiceMessageScreenModel.State.STARTING,
                "record start failed, state=" + currentVoiceState());
        clickElement(requireVoiceScreen(client), VoiceMessageScreenLayout.Element.STOP_RECORDING);
    }

    private void clickElement(VoiceMessageScreen screen, VoiceMessageScreenLayout.Element element) {
        VoiceMessageScreenLayout.Result layout = screen.lastLayoutForTest();
        require(layout != null, "no layout for click on " + element);
        Optional<VoiceMessageScreenLayout.Rect> rect = screen.lastRenderRectForTest(element);
        require(rect.isPresent(), "element not rendered: " + element + " state=" + layout.state());
        VoiceMessageScreenLayout.Rect r = rect.get();
        boolean consumed = screen.mouseClicked(
                new MouseButtonEvent(r.x() + r.width() / 2.0, r.y() + r.height() / 2.0, new MouseButtonInfo(0, 0)),
                false);
        require(consumed, "center click not consumed for " + element);
    }

    private void clickElementQuiet(VoiceMessageScreen screen, VoiceMessageScreenLayout.Element element) {
        Optional<VoiceMessageScreenLayout.Rect> rect = screen.lastRenderRectForTest(element);
        if (rect.isEmpty()) {
            return;
        }
        VoiceMessageScreenLayout.Rect r = rect.get();
        screen.mouseClicked(
                new MouseButtonEvent(r.x() + r.width() / 2.0, r.y() + r.height() / 2.0, new MouseButtonInfo(0, 0)),
                false);
    }

    private void checkRectsEqual(VoiceMessageScreen screen, VoiceMessageScreenLayout.Element element, String label) {
        Optional<VoiceMessageScreenLayout.Rect> render = screen.lastRenderRectForTest(element);
        Optional<VoiceMessageScreenLayout.Rect> hit = screen.lastHitRectForTest(element);
        Optional<VoiceMessageScreenLayout.Rect> focus = screen.lastFocusRectForTest(element);
        boolean ok = render.isPresent() && hit.isPresent() && focus.isPresent()
                && render.get().equals(hit.get()) && render.get().equals(focus.get());
        check(label + "_rects_equal", ok,
                "render=" + render + " hit=" + hit + " focus=" + focus);
    }

    /** Render-vs-focus equality from the same rendered layout (hit rect checked after a click). */
    private void checkRenderFocusEqual(VoiceMessageScreen screen, VoiceMessageScreenLayout.Element element, String label) {
        Optional<VoiceMessageScreenLayout.Rect> render = screen.lastRenderRectForTest(element);
        Optional<VoiceMessageScreenLayout.Rect> focus = screen.lastFocusRectForTest(element);
        boolean ok = render.isPresent() && focus.isPresent() && render.get().equals(focus.get());
        check(label + "_render_focus_equal", ok, "render=" + render + " focus=" + focus);
        if (render.isPresent()) {
            capturedRenderRect = render.get();
            capturedFocusRect = focus.orElse(null);
        }
    }

    private void checkHitEqualsCaptured(VoiceMessageScreen screen, VoiceMessageScreenLayout.Element element, String label) {
        Optional<VoiceMessageScreenLayout.Rect> hit = screen.lastHitRectForTest(element);
        boolean ok = hit.isPresent() && capturedRenderRect != null && hit.get().equals(capturedRenderRect);
        check(label + "_hit_equals_render", ok, "hit=" + hit + " capturedRender=" + capturedRenderRect);
    }

    private VoiceMessageScreenLayout.Rect capturedRenderRect;
    private VoiceMessageScreenLayout.Rect capturedFocusRect;

    private boolean clickEmojiButton(ChatScreen chat, EditBox input) {
        EmojiPickerLayout.Rect btn = EmojiPickerLayout.chatEmojiButtonRect(chat.width, chat.height);
        return ChatEmojiUi.onMouseClicked(chat, input,
                new MouseButtonEvent(btn.x() + btn.width() / 2.0, btn.y() + btn.height() / 2.0, new MouseButtonInfo(0, 0)),
                false);
    }

    private boolean vanillaSuggestionsVisible(ChatScreen chat) {
        try {
            ChatScreenAccessor accessor = (ChatScreenAccessor) (Object) chat;
            var suggestions = accessor.fugu$commandSuggestions();
            return suggestions != null && suggestions.isVisible();
        } catch (Throwable t) {
            return false;
        }
    }

    private String searchQueryOf() {
        try {
            Field field = ChatEmojiUi.class.getDeclaredField("searchQuery");
            field.setAccessible(true);
            Object value = field.get(null);
            return value instanceof String s ? s : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static int queryLen(String query) {
        return query == null ? -1 : query.length();
    }

    private int highlightOf(EditBox input) {
        try {
            return ((MultilineChatAccessor) (Object) input).fugu$highlightPos();
        } catch (Throwable t) {
            return -999;
        }
    }

    private static EditBox inputOf(ChatScreen chatScreen) {
        try {
            Field field = ChatScreen.class.getDeclaredField("input");
            field.setAccessible(true);
            Object value = field.get(chatScreen);
            if (value instanceof EditBox editBox) {
                return editBox;
            }
            throw new IllegalStateException("ChatScreen.input is not an EditBox: " + value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to read ChatScreen.input", e);
        }
    }

    private static int lineHeightOf(ChatScreen screen) {
        var font = screen.getFont();
        return font != null && font.lineHeight > 0
                ? font.lineHeight
                : ChatMultilineText.DEFAULT_LINE_HEIGHT_PX;
    }

    private static String leafName(Minecraft client) {
        try {
            Path gameDir = client.gameDirectory.toPath();
            Path leaf = gameDir.getFileName();
            return leaf == null ? "unknown" : leaf.toString();
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static GuiMessage newestMessage(Minecraft client) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return null;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        return messages.get(0);
    }

    private static List<String> chatStringsNewerThan(Minecraft client, GuiMessage baseline) {
        List<String> out = new ArrayList<>();
        if (client == null || client.gui == null || client.gui.hud == null) {
            return out;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (chat == null) {
            return out;
        }
        List<GuiMessage> messages = ((ChatMessagesAccessor) (Object) chat).fugu$allMessages();
        if (messages == null) {
            return out;
        }
        for (GuiMessage message : messages) {
            if (baseline != null && message == baseline) {
                break;
            }
            if (message != null && message.content() != null) {
                out.add(message.content().getString());
            }
        }
        return out;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client).resolve("screenshots");
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(new ScreenshotRecord(fileName, "screenshots/" + fileName, size));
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

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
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

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(
                        net.minecraft.network.chat.Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }
}
