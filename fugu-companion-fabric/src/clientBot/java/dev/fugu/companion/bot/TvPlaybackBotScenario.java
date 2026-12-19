package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
import dev.fugu.companion.fabric.client.tv.TvClientRuntime;
import dev.fugu.companion.fabric.client.tv.TvControlScreen;
import dev.fugu.companion.fabric.client.tv.TvMediaPlayer;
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
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-280 real-client verification scenario ({@code tv-playback}): teleports in front of the
 * fixture TV, right-clicks it (via {@code keyUse}, which {@code TvClientRuntime} turns into
 * the interact/subscribe flow), pastes a real YouTube URL into the {@code TvControlScreen}
 * EditBox, clicks 「再生」, waits for the server chat {@code tv: accepted}, then waits until
 * the client-side {@code TvMediaPlayer} has decoded real frames before capturing evidence
 * stills. Screenshot/report/timeline plumbing follows {@code TvShowcaseBotScenario}.
 * Verification-only harness; no product code is touched.
 */
public final class TvPlaybackBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int EXPECTED_SCREENSHOTS = 3;
    private static final String YOUTUBE_URL = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    private static final String TP_TO_TV = "60009.0 150 60015.0 180 0";
    private static final String ACCEPTED_NEEDLE = "tv: accepted";
    private static final int JOIN_SETTLE_TICKS = 80;
    private static final int TP_SETTLE_TICKS = 50;
    private static final int SCREEN_OPEN_TIMEOUT_TICKS = 100;
    private static final int SCREEN_CLOSE_TIMEOUT_TICKS = 40;
    private static final int ACCEPTED_TIMEOUT_TICKS = 100;
    private static final int PLAYBACK_TIMEOUT_TICKS = 900;
    private static final long PLAYBACK_MIN_FRAMES = 30L;

    private enum Phase {
        JOIN_WAIT,
        TP_TO_TV_PHASE,
        SHOT_IDLE,
        RIGHT_CLICK,
        RIGHT_CLICK_RELEASE,
        WAIT_SCREEN_OPEN,
        EDIT_URL,
        SHOT_LINK_PASTE,
        CLICK_PLAY,
        WAIT_SCREEN_CLOSE,
        WAIT_ACCEPTED,
        WAIT_PLAYBACK,
        SHOT_PLAY,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private record TimelineEvent(String name, long atMs, String detail) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final List<TimelineEvent> timeline = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_WAIT;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean screenOpened;
    private boolean buttonClicked;
    private boolean acceptedObserved;
    private boolean playbackVerified;
    private long framesDecoded;
    private boolean audioStarted;
    private String activeTvId = "";
    private String playbackStatus = "";
    private String playbackLastError = "";
    private String lastTvLine = "";
    private boolean finished;
    private int failFlushTicks = -1;

    public TvPlaybackBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
            if (hasActiveOverlay(client)) {
                return;
            }
            if (!"tv-playback".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                if (!preservesChatDuringWait(phase)) {
                    clearClientChat(client);
                    clearVanillaToasts(client);
                }
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_WAIT -> tickJoinWait(client, now);
            case TP_TO_TV_PHASE -> tickTeleportToTv(client);
            case SHOT_IDLE -> tickShotIdle(client, now);
            case RIGHT_CLICK -> tickRightClick(client);
            case RIGHT_CLICK_RELEASE -> tickRightClickRelease(client);
            case WAIT_SCREEN_OPEN -> tickWaitScreenOpen(client, now);
            case EDIT_URL -> tickEditUrl(client);
            case SHOT_LINK_PASTE -> tickShotLinkPaste(client, now);
            case CLICK_PLAY -> tickClickPlay(client, now);
            case WAIT_SCREEN_CLOSE -> tickWaitScreenClose(client);
            case WAIT_ACCEPTED -> tickWaitAccepted(client, now);
            case WAIT_PLAYBACK -> tickWaitPlayback(client, now);
            case SHOT_PLAY -> tickShotPlay(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / teleport / idle shot

    private void tickJoinWait(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (client.gui != null && client.gui.hud != null && !client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
        try {
            player.getInventory().setSelectedSlot(8);
        } catch (Throwable ignored) {
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass(
                "join_ready",
                "pos=(" + player.getX() + "," + player.getY() + "," + player.getZ() + ")",
                now);
        timelineEvent("join_ready", "player=" + user);
        tickWait = JOIN_SETTLE_TICKS;
        phase = Phase.TP_TO_TV_PHASE;
    }

    private void tickTeleportToTv(Minecraft client) {
        sendCommand(client, "tp " + user + " " + TP_TO_TV);
        timelineEvent("tp_to_tv", "tp " + TP_TO_TV);
        tickWait = TP_SETTLE_TICKS;
        phase = Phase.SHOT_IDLE;
    }

    private void tickShotIdle(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-tv-idle-aim.png");
        recordPass("shot_01_idle", "file=01-tv-idle-aim.png", now);
        timelineEvent("shot_01_idle", "01-tv-idle-aim.png");
        tickWait = 6;
        phase = Phase.RIGHT_CLICK;
    }

    // ------------------------------------------------------------------ right click -> control screen

    private void tickRightClick(Minecraft client) {
        if (client.gui.screen() != null) {
            return;
        }
        client.options.keyUse.setDown(true);
        timelineEvent("right_click_sent", "keyUse.down=true");
        tickWait = 2;
        phase = Phase.RIGHT_CLICK_RELEASE;
    }

    private void tickRightClickRelease(Minecraft client) {
        client.options.keyUse.setDown(false);
        timelineEvent("right_click_released", "keyUse.down=false");
        subTicks = 0;
        phase = Phase.WAIT_SCREEN_OPEN;
    }

    private void tickWaitScreenOpen(Minecraft client, long now) {
        subTicks++;
        Screen screen = client.gui.screen();
        if (screen instanceof TvControlScreen) {
            screenOpened = true;
            refreshPlaybackSnapshot(null);
            recordPass(
                    "screen_opened",
                    "screen=TvControlScreen activeTvId=" + activeTvId
                            + " subscribed=" + safeSubscribed()
                            + " status=" + playbackStatus,
                    now);
            timelineEvent("screen_opened", "screen=TvControlScreen activeTvId=" + activeTvId);
            subTicks = 0;
            phase = Phase.EDIT_URL;
            return;
        }
        if (subTicks >= SCREEN_OPEN_TIMEOUT_TICKS) {
            refreshPlaybackSnapshot(null);
            throw new IllegalStateException(
                    "TvControlScreen did not open within " + SCREEN_OPEN_TIMEOUT_TICKS
                            + " ticks (waitedTicks=" + subTicks
                            + ", screen=" + (screen == null ? "null" : screen.getClass().getSimpleName())
                            + ", activeTvId=" + activeTvId
                            + ", subscribed=" + safeSubscribed()
                            + ", status=" + playbackStatus
                            + ", lastError=" + playbackLastError + ")");
        }
    }

    // ------------------------------------------------------------------ URL paste + play button

    private void tickEditUrl(Minecraft client) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof TvControlScreen)) {
            throw new IllegalStateException(
                    "Expected TvControlScreen in EDIT_URL, actual="
                            + (screen == null ? "null" : screen.getClass().getSimpleName()));
        }
        List<EditBox> editBoxes = new ArrayList<>();
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof EditBox editBox) {
                editBoxes.add(editBox);
            }
        }
        if (editBoxes.size() != 1) {
            throw new IllegalStateException(
                    "Expected exactly 1 EditBox on TvControlScreen but found " + editBoxes.size());
        }
        EditBox input = editBoxes.get(0);
        input.setValue(YOUTUBE_URL);
        input.setCursorPosition(YOUTUBE_URL.length());
        String value = input.getValue();
        if (!YOUTUBE_URL.equals(value)) {
            throw new IllegalStateException("TvControlScreen URL input did not hold pasted URL: value=" + value);
        }
        timelineEvent("link_paste_set", "url=" + YOUTUBE_URL);
        tickWait = 6;
        phase = Phase.SHOT_LINK_PASTE;
    }

    private void tickShotLinkPaste(Minecraft client, long now) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof TvControlScreen)) {
            throw new IllegalStateException(
                    "TvControlScreen closed before link paste screenshot, actual="
                            + (screen == null ? "null" : screen.getClass().getSimpleName()));
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "09-tv-control-ui-link-paste.png");
        recordPass("link_pasted", "file=09-tv-control-ui-link-paste.png url=" + YOUTUBE_URL, now);
        timelineEvent("link_pasted", "09-tv-control-ui-link-paste.png url=" + YOUTUBE_URL);
        tickWait = 2;
        phase = Phase.CLICK_PLAY;
    }

    private void tickClickPlay(Minecraft client, long now) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof TvControlScreen)) {
            throw new IllegalStateException(
                    "Expected TvControlScreen in CLICK_PLAY, actual="
                            + (screen == null ? "null" : screen.getClass().getSimpleName()));
        }
        Button playButton = findButtonContaining(screen, "再生");
        if (playButton == null) {
            throw new IllegalStateException(
                    "Play button (再生) not found on TvControlScreen: widgets=" + describeWidgets(screen));
        }
        if (!clickWidget(screen, playButton)) {
            throw new IllegalStateException(
                    "Play button click was not dispatched: label=" + playButton.getMessage().getString());
        }
        buttonClicked = true;
        recordPass(
                "play_button_clicked",
                "button=" + playButton.getMessage().getString() + " url=" + YOUTUBE_URL,
                now);
        timelineEvent("play_button_clicked", "button=" + playButton.getMessage().getString());
        subTicks = 0;
        phase = Phase.WAIT_SCREEN_CLOSE;
    }

    private void tickWaitScreenClose(Minecraft client) {
        subTicks++;
        Screen screen = client.gui.screen();
        if (screen == null) {
            timelineEvent("screen_closed", "waitedTicks=" + subTicks);
            subTicks = 0;
            phase = Phase.WAIT_ACCEPTED;
            return;
        }
        if (subTicks >= SCREEN_CLOSE_TIMEOUT_TICKS) {
            refreshPlaybackSnapshot(null);
            throw new IllegalStateException(
                    "TvControlScreen did not close within " + SCREEN_CLOSE_TIMEOUT_TICKS
                            + " ticks after play click (waitedTicks=" + subTicks
                            + ", screen=" + screen.getClass().getSimpleName()
                            + ", activeTvId=" + activeTvId
                            + ", status=" + playbackStatus
                            + ", lastError=" + playbackLastError + ")");
        }
    }

    // ------------------------------------------------------------------ accepted + real playback

    private void tickWaitAccepted(Minecraft client, long now) {
        subTicks++;
        String lastTv = findLastChatLineContaining(client, "tv:");
        if (lastTv != null) {
            lastTvLine = lastTv;
        }
        if (lastTvLine.contains(ACCEPTED_NEEDLE)) {
            acceptedObserved = true;
            recordPass("tv_accepted", "line=" + lastTvLine + " waitedTicks=" + subTicks, now);
            timelineEvent("tv_accepted_detected", "line=" + lastTvLine + " waitedTicks=" + subTicks);
            subTicks = 0;
            phase = Phase.WAIT_PLAYBACK;
            return;
        }
        if (lastTvLine.contains("tv: play: rejected")
                || lastTvLine.contains("tv: rejected")
                || lastTvLine.contains("tv: unavailable")) {
            throw new IllegalStateException(
                    "Server rejected tv play (waitedTicks=" + subTicks + ", line=" + lastTvLine + ")");
        }
        if (subTicks >= ACCEPTED_TIMEOUT_TICKS) {
            refreshPlaybackSnapshot(null);
            throw new IllegalStateException(
                    "No '" + ACCEPTED_NEEDLE + "' chat within " + ACCEPTED_TIMEOUT_TICKS
                            + " ticks (waitedTicks=" + subTicks
                            + ", lastTvLine=" + lastTvLine
                            + ", activeTvId=" + activeTvId
                            + ", subscribed=" + safeSubscribed()
                            + ", status=" + playbackStatus
                            + ", lastError=" + playbackLastError + ")");
        }
    }

    private void tickWaitPlayback(Minecraft client, long now) {
        subTicks++;
        TvMediaPlayer player = safeMediaPlayer();
        refreshPlaybackSnapshot(player);
        if (player != null) {
            String error = safePlayerLastError(player);
            if (!error.isBlank()) {
                throw new IllegalStateException(
                        "TvMediaPlayer reported lastError during playback wait (waitedTicks=" + subTicks
                                + ", lastError=" + error
                                + ", status=" + safePlayerStatus(player)
                                + ", framesDecoded=" + player.framesDecoded()
                                + ", activeTvId=" + activeTvId + ")");
            }
            if (player.isReady() && player.framesDecoded() >= PLAYBACK_MIN_FRAMES) {
                playbackVerified = true;
                String detail = "framesDecoded=" + player.framesDecoded()
                        + " frameSeq=" + player.frameSeq()
                        + " audioStarted=" + player.audioStarted()
                        + " status=" + safePlayerStatus(player)
                        + " activeTvId=" + activeTvId
                        + " waitedTicks=" + subTicks;
                recordPass("playback_verified", detail, now);
                timelineEvent("playback_verified", detail);
                subTicks = 0;
                phase = Phase.SHOT_PLAY;
                return;
            }
        } else if (!playbackLastError.isBlank()) {
            throw new IllegalStateException(
                    "TvClientRuntime reported playbackLastError during playback wait (waitedTicks=" + subTicks
                            + ", lastError=" + playbackLastError
                            + ", status=" + playbackStatus
                            + ", activeTvId=" + activeTvId
                            + ", subscribed=" + safeSubscribed() + ")");
        }
        if (subTicks >= PLAYBACK_TIMEOUT_TICKS) {
            String playerState = player == null
                    ? "mediaPlayer=null"
                    : "isReady=" + player.isReady()
                            + " framesDecoded=" + player.framesDecoded()
                            + " frameSeq=" + player.frameSeq()
                            + " audioStarted=" + player.audioStarted()
                            + " status=" + safePlayerStatus(player)
                            + " lastError=" + safePlayerLastError(player);
            throw new IllegalStateException(
                    "Real playback did not verify within " + PLAYBACK_TIMEOUT_TICKS
                            + " ticks (waitedTicks=" + subTicks
                            + ", " + playerState
                            + ", runtimeStatus=" + playbackStatus
                            + ", runtimeLastError=" + playbackLastError
                            + ", activeTvId=" + activeTvId
                            + ", subscribed=" + safeSubscribed() + ")");
        }
    }

    private void tickShotPlay(Minecraft client, long now) {
        clearVanillaToasts(client);
        TvMediaPlayer player = safeMediaPlayer();
        refreshPlaybackSnapshot(player);
        long frameSeq = player == null ? -1L : player.frameSeq();
        captureScreenshot(client, "10-tv-youtube-rickroll-real-play.png");
        String detail = "file=10-tv-youtube-rickroll-real-play.png"
                + " framesDecoded=" + framesDecoded
                + " frameSeq=" + frameSeq
                + " audioStarted=" + audioStarted
                + " status=" + playbackStatus
                + " activeTvId=" + activeTvId;
        recordPass("shot_10_playback", detail, now);
        timelineEvent("shot_10_playback", detail);
        tickWait = 30;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        refreshPlaybackSnapshot(safeMediaPlayer());
        if (screenshots.size() != EXPECTED_SCREENSHOTS
                || !screenOpened
                || !buttonClicked
                || !acceptedObserved
                || !playbackVerified) {
            throw new IllegalStateException(
                    "tv-playback finish gate failed: screenshots=" + screenshots.size()
                            + "/" + EXPECTED_SCREENSHOTS
                            + " screenOpened=" + screenOpened
                            + " buttonClicked=" + buttonClicked
                            + " acceptedObserved=" + acceptedObserved
                            + " playbackVerified=" + playbackVerified
                            + " framesDecoded=" + framesDecoded
                            + " audioStarted=" + audioStarted
                            + " activeTvId=" + activeTvId
                            + " status=" + playbackStatus
                            + " lastError=" + playbackLastError
                            + " lastTvLine=" + lastTvLine);
        }
        recordPass("cleanup", "screenshots=" + screenshots.size(), now);
        timelineEvent("finish", "screenshots=" + screenshots.size());
        finished = true;
        phase = Phase.DONE;
        writeTimeline(now);
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ playback snapshot helpers

    private void refreshPlaybackSnapshot(TvMediaPlayer player) {
        try {
            String id = TvClientRuntime.activeTvId();
            if (id != null && !id.isBlank()) {
                activeTvId = id;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (player == null) {
                framesDecoded = Math.max(framesDecoded, TvClientRuntime.playbackFramesDecoded());
                audioStarted = audioStarted || TvClientRuntime.playbackAudioStarted();
                String status = TvClientRuntime.playbackStatusDetail();
                if (status != null && !status.isBlank()) {
                    playbackStatus = status;
                }
                String error = TvClientRuntime.playbackLastError();
                playbackLastError = error == null ? "" : error;
            } else {
                framesDecoded = Math.max(framesDecoded, player.framesDecoded());
                audioStarted = audioStarted || player.audioStarted();
                String status = safePlayerStatus(player);
                if (!status.isBlank()) {
                    playbackStatus = status;
                }
                playbackLastError = safePlayerLastError(player);
            }
        } catch (Throwable ignored) {
        }
    }

    private static TvMediaPlayer safeMediaPlayer() {
        try {
            return TvClientRuntime.mediaPlayer();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean safeSubscribed() {
        try {
            return TvClientRuntime.subscribed();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String safePlayerStatus(TvMediaPlayer player) {
        try {
            String status = player.statusDetail();
            return status == null ? "" : status;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safePlayerLastError(TvMediaPlayer player) {
        try {
            String error = player.lastError();
            return error == null ? "" : error;
        } catch (Throwable ignored) {
            return "";
        }
    }

    // ------------------------------------------------------------------ frame / report plumbing

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot tv-playback failed at phase={}: {}", phase, msg, t);
        try {
            if (client != null && client.options != null) {
                client.options.keyUse.setDown(false);
            }
        } catch (Throwable ignored) {
        }
        refreshPlaybackSnapshot(safeMediaPlayer());
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeTimeline(now);
            writeReport("FAIL", msg, now);
        } catch (Throwable ex) {
            LOG.error("Failed to write report.json / playback-timeline.json", ex);
        }
        failFlushTicks = 8;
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

    private void timelineEvent(String name, String detail) {
        timeline.add(new TimelineEvent(name, System.currentTimeMillis(), detail));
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
                        if (size <= 0L) {
                            screenshotError.compareAndSet(
                                    null, new IllegalStateException("Screenshot size 0: " + fileName));
                        }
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
        StringBuilder sb = new StringBuilder(3072);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.TvPlaybackBotScenario\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"screenOpened\": ").append(screenOpened).append(",\n");
        sb.append("  \"buttonClicked\": ").append(buttonClicked).append(",\n");
        sb.append("  \"acceptedObserved\": ").append(acceptedObserved).append(",\n");
        sb.append("  \"playbackVerified\": ").append(playbackVerified).append(",\n");
        sb.append("  \"framesDecoded\": ").append(framesDecoded).append(",\n");
        sb.append("  \"audioStarted\": ").append(audioStarted).append(",\n");
        sb.append("  \"activeTvId\": \"").append(escapeJson(activeTvId)).append("\",\n");
        sb.append("  \"playbackStatus\": \"").append(escapeJson(playbackStatus)).append("\",\n");
        sb.append("  \"playbackLastError\": \"").append(escapeJson(playbackLastError)).append("\",\n");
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
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private void writeTimeline(long finishedAtMs) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path timelinePath = dir.resolve("playback-timeline.json");
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"tv-playback\",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(finishedAtMs).append(",\n");
        sb.append("  \"events\": [\n");
        appendTimelineEvents(sb);
        sb.append("  ],\n");
        sb.append("  \"timelineEvents\": [\n");
        appendTimelineEvents(sb);
        sb.append("  ]\n}\n");
        Files.writeString(timelinePath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote playback timeline to {}", timelinePath);
    }

    private void appendTimelineEvents(StringBuilder sb) {
        for (int i = 0; i < timeline.size(); i++) {
            TimelineEvent event = timeline.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(event.name()))
                    .append("\", \"atMs\": ").append(event.atMs())
                    .append(", \"detail\": \"").append(escapeJson(event.detail())).append("\" }");
            if (i + 1 < timeline.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
    }

    // ------------------------------------------------------------------ screen / chat helpers

    private static boolean preservesChatDuringWait(Phase phase) {
        return phase == Phase.WAIT_SCREEN_CLOSE
                || phase == Phase.WAIT_ACCEPTED
                || phase == Phase.WAIT_PLAYBACK;
    }

    private static Button findButtonContaining(Screen screen, String needle) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button
                    && widget.visible
                    && widget.getMessage().getString().contains(needle)) {
                return button;
            }
        }
        return null;
    }

    private static String describeWidgets(Screen screen) {
        StringBuilder sb = new StringBuilder();
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(widget.getClass().getSimpleName())
                    .append(":'")
                    .append(widget.getMessage().getString())
                    .append('\'');
        }
        return sb.toString();
    }

    private static boolean clickWidget(Screen screen, AbstractWidget widget) {
        double cx = widget.getX() + widget.getWidth() * 0.5;
        double cy = widget.getY() + widget.getHeight() * 0.5;
        try {
            screen.mouseMoved(cx, cy);
        } catch (Throwable ignored) {
        }
        boolean hit = screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        if (hit) {
            return true;
        }
        // mouseClicked did not dispatch (hover state not yet applied in this harness tick);
        // fall back to the same direct press the other clientBot scenarios use.
        if (widget instanceof Button button) {
            button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            return true;
        }
        return false;
    }

    private static String findLastChatLineContaining(Minecraft client, String needle) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return null;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return null;
        }
        List<GuiMessage> messages = accessor.fugu$allMessages();
        if (messages == null) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            GuiMessage message = messages.get(i);
            if (message != null && message.content() != null) {
                String text = message.content().getString();
                if (text != null && text.contains(needle)) {
                    return text;
                }
            }
        }
        return null;
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ") || label.contains("拒否") || label.contains("no") || label.contains("decline") || label.contains("キャンセル") || label.contains("cancel")) {
                    button.onPress(new MouseButtonEvent(button.getX() + button.getWidth() * 0.5, button.getY() + button.getHeight() * 0.5, new MouseButtonInfo(0, 0)));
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

    private static boolean hasActiveOverlay(Minecraft client) {
        try {
            return client != null && client.gui != null && client.gui.overlay() != null;
        } catch (Throwable ignored) {
            return false;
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

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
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
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
