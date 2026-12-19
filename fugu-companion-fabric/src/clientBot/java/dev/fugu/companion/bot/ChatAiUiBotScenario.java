package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
 * B-270 real-client scenario ({@code chat-ai-ui}): on a dedicated Companion client,
 * verify the in-chat AI guidance flow end to end with a synthetic loopback mock LLM.
 *
 * <p>The mock LLM is hosted right here in the clientBot JVM
 * ({@code 127.0.0.1:28999}, the same fixed port the 2-Bot scenario uses), so no extra
 * process or file is needed: {@code real-client-test.ps1} points
 * {@code plugins/FuguChatAi/config.yml} at it before Paper starts and restores the file
 * byte-for-byte afterwards. Flow: normalize consent (revoke), ask a question and confirm
 * it is NOT sent without consent while the consent guide with a clickable grant button
 * appears, click the actual grant button through ChatScreen's own component-click
 * handler, then ask a question against a slow mock (stage lines are a hard PASS
 * condition: at least two distinct stage keywords must appear before the answer) and
 * a second question against an instant mock (answer must arrive promptly; intermediate
 * stages may be omitted), and finally read {@code /ai docs}. Player commands keep an
 * 11.5s wall-clock gap (command-spam threshold 10s and the AI cooldown 10s).
 *
 * <p>Action bars are out of scope here by design: until B-270-specific equivalent
 * evidence and a separate owner-use approval exist, chat-only is the contract, and the
 * 2-Bot scenario asserts that no {@code [AI]} action bar is sent at all.
 *
 * <p>Design section 7.4(b) (Core absent / old-API configuration) is deliberately NOT
 * covered by this scenario: it needs a separately staged server configuration and a
 * separate approval, so it remains unimplemented here rather than silently skipped
 * (Patrol D [P2 D-2]); arbitration cases are delegated to unit tests, and the missing
 * Core-absent real-client evidence is recorded in the L5 report as a known gap.
 */
public final class ChatAiUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 300_000L;
    private static final int EXPECTED_SCREENSHOTS = 6;
    // Slow-mock PASS gate (Patrol D [P2 D-2]): at least this many distinct stage
    // keywords must appear before the answer. ProgressNotifier sends the ACCEPTED
    // line immediately, then THINKING (>=300ms) / INVESTIGATING (>=500ms) /
    // COMPOSING against a 3s mock, so >=2 is a conservative floor.
    private static final int MIN_SLOW_STAGE_KEYWORDS = 2;
    // Fast-mock PASS gate: the answer must arrive well within this window
    // (intermediate stages may legitimately be omitted for instant responses).
    private static final long FAST_ANSWER_BUDGET_MS = 8_000L;
    private static final long COMMAND_GAP_MS = 11_500L;
    private static final int MOCK_PORT = 28999;
    private static final String MOCK_TOKEN = "MOCKCLIENTANSWER";
    private static final String[] STAGE_KEYWORDS = {"思考中", "調査中", "回答を作成中", "質問を受け付けました"};

    private enum Phase {
        WAIT_JOIN,
        OPEN_CHAT,
        SEND_REVOKE,
        WAIT_REVOKE,
        SEND_Q1,
        WAIT_CONSENT,
        SHOT_AND_GRANT,
        WAIT_GRANTED,
        SHOT_GRANTED,
        SEND_Q2,
        WAIT_ANSWER,
        SHOT_ANSWER,
        SEND_Q3,
        WAIT_Q3,
        SHOT_Q3,
        SEND_DOCS,
        WAIT_DOCS,
        SHOT_DOCS,
        CLEANUP,
        WAIT_CLEANUP,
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
    private int fuguErrors;

    private long lastSentAtMs = Long.MIN_VALUE / 2;
    private long phaseDeadlineMs;
    // Chat history is newest-first (index 0 = latest), so baselines are the newest
    // GuiMessage reference at send time, never a list size (Run1 failure 2026-12-19).
    private GuiMessage q2ChatBaseline;
    private GuiMessage docsChatBaseline;
    private boolean slowShotTaken;
    private boolean consentGuideSeen;
    private boolean grantClicked;
    private boolean grantedSeen;
    private boolean answerSeen;
    private boolean docsSeen;
    private final Set<String> stagesSeen = new LinkedHashSet<>();
    private GuiMessage q3ChatBaseline;
    private long fastSentAtMs = -1L;
    private long fastElapsedMs = -1L;
    private boolean fastAnswerSeen;
    private final Set<String> fastStagesSeen = new LinkedHashSet<>();

    private HttpServer mockServer;
    private volatile long mockDelayMs;
    private final AtomicInteger mockRequests = new AtomicInteger();

    public ChatAiUiBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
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
            clearVanillaToasts(client);
            if (!"chat-ai-ui".equals(scenario)) {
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
            case OPEN_CHAT -> tickOpenChat(client, now);
            case SEND_REVOKE -> tickSendRevoke(client, now);
            case WAIT_REVOKE -> tickWaitRevoke(client, now);
            case SEND_Q1 -> tickSendQ1(client, now);
            case WAIT_CONSENT -> tickWaitConsent(client, now);
            case SHOT_AND_GRANT -> tickShotAndGrant(client, now);
            case WAIT_GRANTED -> tickWaitGranted(client, now);
            case SHOT_GRANTED -> tickShotGranted(client, now);
            case SEND_Q2 -> tickSendQ2(client, now);
            case WAIT_ANSWER -> tickWaitAnswer(client, now);
            case SHOT_ANSWER -> tickShotAnswer(client, now);
            case SEND_Q3 -> tickSendQ3(client, now);
            case WAIT_Q3 -> tickWaitQ3(client, now);
            case SHOT_Q3 -> tickShotQ3(client, now);
            case SEND_DOCS -> tickSendDocs(client, now);
            case WAIT_DOCS -> tickWaitDocs(client, now);
            case SHOT_DOCS -> tickShotDocs(client, now);
            case CLEANUP -> tickCleanup(client, now);
            case WAIT_CLEANUP -> tickWaitCleanup(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // --- Phases ---------------------------------------------------------------

    private void tickWaitJoin(Minecraft client, long now) {
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 600) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        startMockLlm();
        clearClientChat(client);
        recordPass("join", "user=" + user + " mockLlm=127.0.0.1:" + MOCK_PORT, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.OPEN_CHAT;
    }

    private void tickOpenChat(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        recordPass("chat_open", "ChatScreen open for /ai guidance screenshots", now);
        subTicks = 0;
        tickWait = 1;
        phase = Phase.SEND_REVOKE;
    }

    private void tickSendRevoke(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        sendCommand(client, "ai consent revoke");
        lastSentAtMs = now;
        recordPass("normalize_revoke", "sent /ai consent revoke (fresh consent state)", now);
        phaseDeadlineMs = now + 25_000L;
        tickWait = 1;
        phase = Phase.WAIT_REVOKE;
    }

    private void tickWaitRevoke(Minecraft client, long now) {
        if (now < phaseDeadlineMs && !gapReady(now)) {
            return;
        }
        recordPass("normalize_wait", "revoke settled window elapsed", now);
        tickWait = 1;
        phase = Phase.SEND_Q1;
    }

    private void tickSendQ1(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        sendCommand(client, "ai 今日のデイリー依頼の受け方を教えてください");
        lastSentAtMs = now;
        recordPass("question_no_consent", "sent question without consent (must not reach mock)", now);
        phaseDeadlineMs = now + 30_000L;
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_CONSENT;
    }

    private void tickWaitConsent(Minecraft client, long now) {
        if (chatContains(client, "同意する")) {
            consentGuideSeen = true;
        }
        Style grant = findGrantStyle(client);
        if (grant != null && consentGuideSeen && gapReady(now)) {
            if (mockRequests.get() != 0) {
                throw new IllegalStateException(
                        "Question without consent reached the mock LLM (requests=" + mockRequests.get() + ")");
            }
            recordPass(
                    "consent_guide",
                    "guide with clickable grant button seen; mockRequests=0 before grant",
                    now);
            subTicks = 0;
            tickWait = 1;
            phase = Phase.SHOT_AND_GRANT;
            return;
        }
        subTicks++;
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException(
                    "Consent guide / grant button not found within 30s (guideSeen=" + consentGuideSeen + ")");
        }
    }

    private void tickShotAndGrant(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof ChatScreen chatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        Style grant = findGrantStyle(client);
        if (grant == null) {
            throw new IllegalStateException("Grant button style disappeared before the screenshot/click");
        }
        captureScreenshot(client, "01-consent-guide.png");
        // Real click path: run the actual button component's Style through ChatScreen's
        // own handler (same route a mouse click takes), never a direct sendCommand.
        clickComponentStyle(chatScreen, grant);
        grantClicked = true;
        lastSentAtMs = now; // the click executes a player command; keep the spam gap honest
        recordPass("grant_clicked", "clicked actual [同意する] button via handleComponentClicked", now);
        phaseDeadlineMs = now + 30_000L;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WAIT_GRANTED;
    }

    private void tickWaitGranted(Minecraft client, long now) {
        List<String> lines = chatStrings(client, 0);
        for (String line : lines) {
            if (line.contains("同意") && (line.contains("完了") || line.contains("しました") || line.contains("有効"))) {
                grantedSeen = true;
                break;
            }
        }
        if (grantedSeen) {
            recordPass("consent_granted", "grant completion line seen in chat", now);
            tickWait = 2;
            phase = Phase.SHOT_GRANTED;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException("Consent grant completion line not seen within 30s after click");
        }
    }

    private void tickShotGranted(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "02-consent-granted.png");
        recordPass("granted_shot", "screenshot=02-consent-granted.png", now);
        tickWait = 1;
        phase = Phase.SEND_Q2;
    }

    private void tickSendQ2(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        mockDelayMs = 3_000L; // slow mock -> stage lines should appear before the answer
        q2ChatBaseline = newestMessage(client);
        sendCommand(client, "ai 今日のデイリー依頼の受け方を教えてください");
        lastSentAtMs = now;
        recordPass("question_slow", "sent consented question against 3s-delay mock", now);
        phaseDeadlineMs = now + 40_000L;
        subTicks = 0;
        tickWait = 1;
        phase = Phase.WAIT_ANSWER;
    }

    private void tickWaitAnswer(Minecraft client, long now) {
        List<String> lines = chatStringsNewerThan(client, q2ChatBaseline);
        for (String line : lines) {
            for (String keyword : STAGE_KEYWORDS) {
                if (line.contains(keyword)) {
                    stagesSeen.add(keyword);
                }
            }
            if (line.contains(MOCK_TOKEN)) {
                answerSeen = true;
            }
        }
        if (!slowShotTaken && !stagesSeen.isEmpty() && !answerSeen) {
            captureScreenshot(client, "03-slow-stages.png");
            slowShotTaken = true;
            recordPass("slow_stage_shot", "stagesSeen=" + String.join(",", stagesSeen), now);
            tickWait = 1;
            return;
        }
        if (answerSeen) {
            if (!slowShotTaken) {
                captureScreenshot(client, "03-slow-stages.png");
                slowShotTaken = true;
            }
            recordPass(
                    "answer_seen",
                    "mock answer in chat; stagesSeen=" + String.join(",", stagesSeen)
                            + " mockRequests=" + mockRequests.get(),
                    now);
            tickWait = 2;
            phase = Phase.SHOT_ANSWER;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException(
                    "Mock answer not seen within 40s (stagesSeen=" + stagesSeen
                            + ", mockRequests=" + mockRequests.get() + ")");
        }
    }

    private void tickShotAnswer(Minecraft client, long now) {
        mockDelayMs = 0L;
        clearVanillaToasts(client);
        captureScreenshot(client, "04-answer.png");
        recordPass("answer_shot", "screenshot=04-answer.png", now);
        tickWait = 1;
        phase = Phase.SEND_Q3;
    }

    private void tickSendQ3(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        mockDelayMs = 0L; // instant mock: intermediate stages may be omitted entirely
        q3ChatBaseline = newestMessage(client);
        fastSentAtMs = now;
        sendCommand(client, "ai 高速モックへの確認質問です");
        lastSentAtMs = now;
        recordPass("question_fast", "sent consented question against instant mock", now);
        phaseDeadlineMs = now + 20_000L;
        tickWait = 1;
        phase = Phase.WAIT_Q3;
    }

    private void tickWaitQ3(Minecraft client, long now) {
        List<String> lines = chatStringsNewerThan(client, q3ChatBaseline);
        for (String line : lines) {
            for (String keyword : STAGE_KEYWORDS) {
                if (line.contains(keyword)) {
                    fastStagesSeen.add(keyword);
                }
            }
            if (line.contains(MOCK_TOKEN)) {
                fastAnswerSeen = true;
            }
        }
        if (fastAnswerSeen) {
            fastElapsedMs = now - fastSentAtMs;
            recordPass(
                    "fast_answer_seen",
                    "instant mock answer in chat; elapsedMs=" + fastElapsedMs
                            + " fastStagesSeen=" + String.join(",", fastStagesSeen),
                    now);
            tickWait = 2;
            phase = Phase.SHOT_Q3;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException("Instant-mock answer not seen within 20s");
        }
    }

    private void tickShotQ3(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "06-fast-answer.png");
        recordPass("fast_answer_shot", "screenshot=06-fast-answer.png", now);
        tickWait = 1;
        phase = Phase.SEND_DOCS;
    }

    private void tickSendDocs(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        if (!(client.gui.screen() instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            tickWait = 2;
            return;
        }
        docsChatBaseline = newestMessage(client);
        sendCommand(client, "ai docs");
        lastSentAtMs = now;
        recordPass("docs_sent", "sent /ai docs after the answer", now);
        phaseDeadlineMs = now + 30_000L;
        tickWait = 1;
        phase = Phase.WAIT_DOCS;
    }

    private void tickWaitDocs(Minecraft client, long now) {
        List<String> lines = chatStringsNewerThan(client, docsChatBaseline);
        for (String line : lines) {
            if (line.contains("ガイド") || line.contains("はじめに") || line.contains("生活職")) {
                docsSeen = true;
                break;
            }
        }
        if (docsSeen) {
            recordPass("docs_seen", "docs listing line seen in chat", now);
            tickWait = 2;
            phase = Phase.SHOT_DOCS;
            return;
        }
        if (now > phaseDeadlineMs) {
            throw new IllegalStateException("/ai docs listing not seen within 30s");
        }
    }

    private void tickShotDocs(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "05-docs.png");
        recordPass("docs_shot", "screenshot=05-docs.png", now);
        tickWait = 1;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client, long now) {
        if (!gapReady(now)) {
            return;
        }
        sendCommand(client, "ai consent revoke");
        lastSentAtMs = now;
        recordPass("cleanup_revoke", "sent final /ai consent revoke", now);
        phaseDeadlineMs = now + 8_000L;
        tickWait = 1;
        phase = Phase.WAIT_CLEANUP;
    }

    private void tickWaitCleanup(Minecraft client, long now) {
        if (now < phaseDeadlineMs) {
            return;
        }
        recordPass("cleanup_wait", "cleanup settle window elapsed", now);
        tickWait = 1;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        // Stage gates (Patrol D [P2 D-2]): the slow case must actually show stages
        // (>= MIN_SLOW_STAGE_KEYWORDS distinct keywords before its answer), and the
        // instant case must answer promptly (stages may be omitted there).
        boolean slowStagesOk = stagesSeen.size() >= MIN_SLOW_STAGE_KEYWORDS;
        boolean fastOk = fastAnswerSeen && fastElapsedMs >= 0L && fastElapsedMs < FAST_ANSWER_BUDGET_MS;
        boolean pass = consentGuideSeen
                && grantClicked
                && grantedSeen
                && answerSeen
                && slowStagesOk
                && fastOk
                && docsSeen
                && mockRequests.get() >= 1
                && fuguErrors == 0
                && screenshots.size() == EXPECTED_SCREENSHOTS;
        String error = null;
        if (!pass) {
            error = "chat-ai-ui incomplete: guide=" + consentGuideSeen
                    + " clicked=" + grantClicked
                    + " granted=" + grantedSeen
                    + " answer=" + answerSeen
                    + " slowStages=" + stagesSeen.size() + "/" + MIN_SLOW_STAGE_KEYWORDS
                    + " fastOk=" + fastOk + "(elapsedMs=" + fastElapsedMs + ")"
                    + " docs=" + docsSeen
                    + " mockRequests=" + mockRequests.get()
                    + " fuguErrors=" + fuguErrors
                    + " screenshots=" + screenshots.size();
        }
        closeCurrentScreen(client);
        stopMockLlm();
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL", error, now);
        shutdownClient(client);
    }

    // --- Synthetic mock LLM (loopback, hosted in this client JVM) -------------

    private void startMockLlm() {
        try {
            mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", MOCK_PORT), 0);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Mock LLM port 127.0.0.1:" + MOCK_PORT + " is unavailable (not killed; free it and rerun): "
                            + e.getMessage(),
                    e);
        }
        mockServer.createContext(
                "/",
                exchange -> {
                    try {
                        String path = exchange.getRequestURI().getPath();
                        if (!"POST".equals(exchange.getRequestMethod()) || !path.endsWith("/chat/completions")) {
                            byte[] body = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.sendResponseHeaders(404, body.length);
                            try (OutputStream os = exchange.getResponseBody()) {
                                os.write(body);
                            }
                            return;
                        }
                        // Body is synthetic-only traffic; drain and discard (never logged).
                        exchange.getRequestBody().readAllBytes();
                        mockRequests.incrementAndGet();
                        long delay = mockDelayMs;
                        if (delay > 0L) {
                            try {
                                Thread.sleep(delay);
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                            }
                        }
                        String json = "{"
                                + "\"id\":\"chatcmpl-mock-client\","
                                + "\"object\":\"chat.completion\","
                                + "\"model\":\"mock-gemini\","
                                + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                                + "\"content\":\"" + MOCK_TOKEN + " 合成モックの回答です。\"},"
                                + "\"finish_reason\":\"stop\"}],"
                                + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5,\"total_tokens\":15}"
                                + "}";
                        byte[] body = json.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                        exchange.sendResponseHeaders(200, body.length);
                        try (OutputStream os = exchange.getResponseBody()) {
                            os.write(body);
                        }
                    } catch (Throwable ignored) {
                        // Client went away mid-response; nothing to do.
                    } finally {
                        exchange.close();
                    }
                });
        mockServer.setExecutor(
                Executors.newCachedThreadPool(
                        runnable -> {
                            Thread thread = new Thread(runnable, "b270-mock-llm");
                            thread.setDaemon(true);
                            return thread;
                        }));
        mockServer.start();
        LOG.info("clientBot chat-ai-ui mock LLM listening on 127.0.0.1:{}", MOCK_PORT);
    }

    private void stopMockLlm() {
        if (mockServer != null) {
            try {
                mockServer.stop(0);
            } catch (Throwable ignored) {
                // best effort
            }
            mockServer = null;
        }
    }

    // --- Chat inspection / clicking -------------------------------------------

    /**
     * Newest chat message (index 0; history is newest-first). {@code null} when the
     * history is empty or unavailable. Baselines must be captured by reference, not
     * by list size: new messages are prepended, so a size-based slice reads old tail
     * entries instead of arrivals (Run1 failure, 2026-12-19).
     */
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

    /**
     * Plain texts of messages newer than {@code baseline}: scans from index 0 and
     * stops (exclusive) at the baseline reference. A {@code null} baseline (empty
     * history at send time) collects everything, and if the baseline has been
     * trimmed away the scan simply runs to the end (arrivals stay at the head).
     */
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

    private static List<String> chatStrings(Minecraft client, int fromIndex) {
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
        int start = Math.max(0, Math.min(fromIndex, messages.size()));
        for (int i = start; i < messages.size(); i++) {
            GuiMessage message = messages.get(i);
            if (message != null && message.content() != null) {
                out.add(message.content().getString());
            }
        }
        return out;
    }

    private static boolean chatContains(Minecraft client, String needle) {
        for (String line : chatStrings(client, 0)) {
            if (line.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    /** Newest grant-button Style whose click runs {@code ai consent grant ...} (nonce never logged). */
    private static Style findGrantStyle(Minecraft client) {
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
            Style style = findStyleWithCommandPrefix(message.content(), "ai consent grant ", 0);
            if (style == null) {
                style = findStyleWithCommandPrefix(message.content(), "/ai consent grant ", 0);
            }
            if (style != null) {
                return style;
            }
        }
        return null;
    }

    private static Style findStyleWithCommandPrefix(Component component, String prefix, int depth) {
        if (component == null || depth > 8) {
            return null;
        }
        Style style = component.getStyle();
        ClickEvent event = style.getClickEvent();
        if (event instanceof ClickEvent.RunCommand run && run.command().startsWith(prefix)) {
            return style;
        }
        List<Component> siblings = component.getSiblings();
        if (siblings != null) {
            for (Component sibling : siblings) {
                Style nested = findStyleWithCommandPrefix(sibling, prefix, depth + 1);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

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

    // --- Shared harness helpers -------------------------------------------------

    private boolean gapReady(long now) {
        return now - lastSentAtMs >= COMMAND_GAP_MS;
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot chat-ai-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stopMockLlm();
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
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        Path reportPath = dir.resolve("report.json");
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
        sb.append("    \"consentGuideSeen\": ").append(consentGuideSeen).append(",\n");
        sb.append("    \"grantClicked\": ").append(grantClicked).append(",\n");
        sb.append("    \"grantedSeen\": ").append(grantedSeen).append(",\n");
        sb.append("    \"answerSeen\": ").append(answerSeen).append(",\n");
        sb.append("    \"docsSeen\": ").append(docsSeen).append(",\n");
        sb.append("    \"mockRequests\": ").append(mockRequests.get()).append(",\n");
        sb.append("    \"stagesSeen\": \"").append(escapeJson(String.join(",", stagesSeen))).append("\",\n");
        sb.append("    \"slowStageCount\": ").append(stagesSeen.size()).append(",\n");
        sb.append("    \"fastAnswerSeen\": ").append(fastAnswerSeen).append(",\n");
        sb.append("    \"fastElapsedMs\": ").append(fastElapsedMs).append(",\n");
        sb.append("    \"fastStagesSeen\": \"").append(escapeJson(String.join(",", fastStagesSeen))).append("\",\n");
        sb.append("    \"fuguErrors\": ").append(fuguErrors).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        String json = sb.toString();
        Files.writeString(reportPath, json, StandardCharsets.UTF_8);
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
