package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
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
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-234b supplement real-client visual showcase scenario ({@code b234b-tv-showcase}):
 * teleports through the RCON-built Fugu TV showroom poses and captures OpenGL evidence
 * stills (showroom / 4x3 THEATER / 3x2 WIDE / 1x1 SMALL / inventory TV items /
 * {@code /tv} chat response / YouTube link pasted into the chat input /
 * {@code tv: accepted} response). Every teleport and capture instant is written to
 * {@code showcase-timeline.json} so shots can be matched against FrameCaptureRecorder
 * {@code timing.tsv} frames. Verification-only harness; no product code is touched.
 */
public final class TvShowcaseBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final int EXPECTED_SCREENSHOTS = 8;
    private static final String LINK_COMMAND = "/tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    private static final String LINK_COMMAND_NO_SLASH = "tv play https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    private static final String LINK_ACCEPTED_NEEDLE = "tv: accepted";
    private static final String LINK_UNAVAILABLE_NEEDLE = "tv: unavailable";
    private static final int LINK_ACCEPT_TIMEOUT_TICKS = 100;
    private static final int LINK_PLAY_MAX_ATTEMPTS = 3;
    private static final int JOIN_SETTLE_TICKS = 80;
    private static final int TP_SETTLE_TICKS = 50;
    private static final int HOLD_TICKS = 30;
    private static final String TP_SHOWROOM = "60009.0 150 60012.3 180 -4";
    private static final String TP_THEATER = "60008.0 150 60007.8 180 -14.5";
    private static final String TP_WIDE = "60013.5 150 60006.8 180 13";
    private static final String TP_SMALL = "60003.5 150 60005.4 180 -1";

    private enum Phase {
        JOIN_WAIT,
        TP_SHOWROOM,
        SHOT_01,
        TP_THEATER,
        SHOT_02,
        TP_WIDE,
        SHOT_03,
        TP_SMALL,
        SHOT_04,
        TP_INVENTORY,
        INV_OPEN,
        SHOT_05,
        INV_CLOSE,
        TV_CMD,
        SHOT_06,
        LINK_PASTE_OPEN,
        LINK_PASTE_SET,
        LINK_PASTE_SHOT,
        LINK_PLAY_SEND,
        LINK_PLAY_WAIT,
        LINK_PLAY_SHOT,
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
    private int overlayCooldownTicks;
    private int linkPlayAttempts;
    private int linkPlayWaitTicks;
    private boolean linkAcceptedObserved;
    private String linkLastTvLine = "";
    private boolean finished;
    private int failFlushTicks = -1;

    public TvShowcaseBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
                overlayCooldownTicks = 35;
                return;
            }
            if (overlayCooldownTicks > 0) {
                overlayCooldownTicks--;
                clearVanillaToasts(client);
                return;
            }
            if (!"b234b-tv-showcase".equals(scenario)) {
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
            case TP_SHOWROOM -> tickTeleport(client, TP_SHOWROOM, "tp_showroom", TP_SETTLE_TICKS, Phase.SHOT_01);
            case SHOT_01 -> tickShot(client, now, "01-showroom-rickroll.png", "showroom_rickroll",
                    "shot_01_showroom", HOLD_TICKS, Phase.TP_THEATER, true);
            case TP_THEATER -> tickTeleport(client, TP_THEATER, "tp_theater", TP_SETTLE_TICKS, Phase.SHOT_02);
            case SHOT_02 -> tickShot(client, now, "02-theater-rickroll.png", "theater_rickroll",
                    "shot_02_theater", HOLD_TICKS, Phase.TP_WIDE, true);
            case TP_WIDE -> tickTeleport(client, TP_WIDE, "tp_wide", TP_SETTLE_TICKS, Phase.SHOT_03);
            case SHOT_03 -> tickShot(client, now, "03-wide-rickroll.png", "wide_rickroll",
                    "shot_03_wide", HOLD_TICKS, Phase.TP_SMALL, true);
            case TP_SMALL -> tickTeleport(client, TP_SMALL, "tp_small", TP_SETTLE_TICKS, Phase.SHOT_04);
            case SHOT_04 -> tickShot(client, now, "04-small-rickroll.png", "small_rickroll",
                    "shot_04_small", HOLD_TICKS, Phase.TP_INVENTORY, true);
            case TP_INVENTORY -> tickTeleport(client, TP_SHOWROOM, "tp_showroom_inventory", 30, Phase.INV_OPEN);
            case INV_OPEN -> tickInventoryOpen(client);
            case SHOT_05 -> tickShot(client, now, "05-inventory-tv-items.png", "inventory_tv_items",
                    "shot_05_inventory", 0, Phase.INV_CLOSE, true);
            case INV_CLOSE -> tickInventoryClose(client);
            case TV_CMD -> tickTvCommand(client);
            case SHOT_06 -> tickShot(client, now, "06-tv-command.png", "tv_command",
                    "shot_06_tv_command", 6, Phase.LINK_PASTE_OPEN, false);
            case LINK_PASTE_OPEN -> tickLinkPasteOpen(client);
            case LINK_PASTE_SET -> tickLinkPasteSet(client);
            case LINK_PASTE_SHOT -> tickLinkPasteShot(client, now);
            case LINK_PLAY_SEND -> tickLinkPlaySend(client);
            case LINK_PLAY_WAIT -> tickLinkPlayWait(client);
            case LINK_PLAY_SHOT -> tickLinkPlayShot(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / teleport / shot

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
        phase = Phase.TP_SHOWROOM;
    }

    private void tickTeleport(Minecraft client, String coords, String eventName, int settleTicks, Phase next) {
        sendCommand(client, "tp " + user + " " + coords);
        timelineEvent(eventName, "tp " + coords);
        tickWait = settleTicks;
        phase = next;
    }

    private void tickShot(
            Minecraft client,
            long now,
            String fileName,
            String stepName,
            String eventName,
            int waitTicks,
            Phase next,
            boolean cleanChat) {
        if (cleanChat) {
            prepareCleanFrame(client);
        } else {
            clearVanillaToasts(client);
        }
        captureScreenshot(client, fileName);
        recordPass(stepName, "file=" + fileName, now);
        timelineEvent(eventName, fileName);
        tickWait = waitTicks;
        phase = next;
    }

    private void tickInventoryOpen(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        client.gui.setScreen(new InventoryScreen(player));
        timelineEvent("inventory_open", "screen=InventoryScreen");
        tickWait = 8;
        phase = Phase.SHOT_05;
    }

    private void tickInventoryClose(Minecraft client) {
        client.gui.setScreen(null);
        if (client.gui != null && client.gui.hud != null && client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        tickWait = 10;
        phase = Phase.TV_CMD;
    }

    private void tickTvCommand(Minecraft client) {
        sendCommand(client, "tv");
        timelineEvent("tv_command_sent", "cmd=/tv");
        tickWait = 12;
        phase = Phase.SHOT_06;
    }

    private void tickLinkPasteOpen(Minecraft client) {
        // Clear the /tv help output from shot 06 so the paste shot is clean, then open chat.
        clearClientChat(client);
        clearVanillaToasts(client);
        client.gui.setScreen(new ChatScreen("", false));
        timelineEvent("link_paste_open", "screen=ChatScreen");
        tickWait = 4;
        phase = Phase.LINK_PASTE_SET;
    }

    private void tickLinkPasteSet(Minecraft client) {
        Screen screen = client.gui.screen();
        if (!(screen instanceof ChatScreen)) {
            client.gui.setScreen(new ChatScreen("", false));
            timelineEvent("link_paste_reopen", "screen=" + (screen == null ? "null" : screen.getClass().getSimpleName()));
            tickWait = 2;
            return;
        }
        EditBox input = findChatInput(screen);
        input.setValue(LINK_COMMAND);
        input.setCursorPosition(LINK_COMMAND.length());
        String value = input.getValue();
        if (!LINK_COMMAND.equals(value)) {
            throw new IllegalStateException("Chat input did not hold pasted link: value=" + value);
        }
        timelineEvent("link_paste_set", "cmd=" + LINK_COMMAND);
        tickWait = 6;
        phase = Phase.LINK_PASTE_SHOT;
    }

    private void tickLinkPasteShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof ChatScreen)) {
            throw new IllegalStateException("ChatScreen closed before link paste screenshot");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "07-tv-link-paste-input.png");
        recordPass("link_paste_input", "file=07-tv-link-paste-input.png cmd=" + LINK_COMMAND, now);
        timelineEvent("shot_07_link_paste", "07-tv-link-paste-input.png");
        closeCurrentScreen(client);
        tickWait = 6;
        phase = Phase.LINK_PLAY_SEND;
    }

    private void tickLinkPlaySend(Minecraft client) {
        if (client.gui != null && client.gui.hud != null && client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, LINK_COMMAND_NO_SLASH);
        linkPlayAttempts = 1;
        linkPlayWaitTicks = 0;
        linkAcceptedObserved = false;
        linkLastTvLine = "";
        timelineEvent("link_play_sent", "attempt=1 cmd=" + LINK_COMMAND);
        phase = Phase.LINK_PLAY_WAIT;
    }

    private void tickLinkPlayWait(Minecraft client) {
        linkPlayWaitTicks++;
        String lastTvLine = findLastChatLineContaining(client, "tv:");
        if (lastTvLine != null) {
            linkLastTvLine = lastTvLine;
        }
        String acceptedLine = findLastChatLineContaining(client, LINK_ACCEPTED_NEEDLE);
        if (acceptedLine != null) {
            linkAcceptedObserved = true;
            linkLastTvLine = acceptedLine;
            timelineEvent(
                    "link_play_accepted_detected",
                    "attempt=" + linkPlayAttempts + " waitedTicks=" + linkPlayWaitTicks);
            phase = Phase.LINK_PLAY_SHOT;
            return;
        }
        String unavailableLine = findLastChatLineContaining(client, LINK_UNAVAILABLE_NEEDLE);
        if (unavailableLine != null) {
            linkLastTvLine = unavailableLine;
            if (retryLinkPlay(client, "unavailable")) {
                return;
            }
            timelineEvent(
                    "link_play_unavailable", "attempt=" + linkPlayAttempts + " waitedTicks=" + linkPlayWaitTicks);
            phase = Phase.LINK_PLAY_SHOT;
            return;
        }
        if (linkPlayWaitTicks >= LINK_ACCEPT_TIMEOUT_TICKS) {
            if (retryLinkPlay(client, "timeout")) {
                return;
            }
            timelineEvent(
                    "link_play_wait_timeout",
                    "attempt=" + linkPlayAttempts + " waitedTicks=" + linkPlayWaitTicks);
            phase = Phase.LINK_PLAY_SHOT;
        }
    }

    private boolean retryLinkPlay(Minecraft client, String reason) {
        if (linkPlayAttempts >= LINK_PLAY_MAX_ATTEMPTS) {
            return false;
        }
        linkPlayAttempts++;
        linkPlayWaitTicks = 0;
        clearClientChat(client);
        sendCommand(client, LINK_COMMAND_NO_SLASH);
        timelineEvent(
                "link_play_retry",
                "reason=" + reason + " attempt=" + linkPlayAttempts + " cmd=" + LINK_COMMAND);
        return true;
    }

    private void tickLinkPlayShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "08-tv-link-play-accepted.png");
        recordPass(
                "link_play_accepted",
                "file=08-tv-link-play-accepted.png acceptedObserved="
                        + linkAcceptedObserved
                        + " attempts="
                        + linkPlayAttempts
                        + " waitedTicks="
                        + linkPlayWaitTicks
                        + " lastTvLine="
                        + linkLastTvLine,
                now);
        timelineEvent(
                "shot_08_link_play",
                "file=08-tv-link-play-accepted.png acceptedObserved=" + linkAcceptedObserved);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private static boolean preservesChatDuringWait(Phase phase) {
        return phase == Phase.SHOT_06
                || phase == Phase.LINK_PASTE_OPEN
                || phase == Phase.LINK_PASTE_SET
                || phase == Phase.LINK_PASTE_SHOT
                || phase == Phase.LINK_PLAY_WAIT
                || phase == Phase.LINK_PLAY_SHOT;
    }

    private static EditBox findChatInput(Screen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof EditBox editBox) {
                return editBox;
            }
        }
        throw new IllegalStateException(
                "ChatScreen missing EditBox input: screen=" + screen.getClass().getSimpleName());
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

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SCREENSHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SCREENSHOTS + " screenshots but got " + screenshots.size());
        }
        recordPass("cleanup", "screenshots=" + screenshots.size(), now);
        timelineEvent("finish", "screenshots=" + screenshots.size());
        finished = true;
        phase = Phase.DONE;
        writeTimeline(now);
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ frame / report plumbing

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b234b-tv-showcase failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeTimeline(now);
            writeReport("FAIL", msg, now);
        } catch (Throwable ex) {
            LOG.error("Failed to write report.json / showcase-timeline.json", ex);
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
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.TvShowcaseBotScenario\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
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
        Path timelinePath = dir.resolve("showcase-timeline.json");
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");
        sb.append("  \"scenario\": \"b234b-tv-showcase\",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(finishedAtMs).append(",\n");
        sb.append("  \"events\": [\n");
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
        sb.append("  ]\n}\n");
        Files.writeString(timelinePath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote showcase timeline to {}", timelinePath);
    }

    // ------------------------------------------------------------------ screen / chat helpers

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

    private static void prepareCleanFrame(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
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
