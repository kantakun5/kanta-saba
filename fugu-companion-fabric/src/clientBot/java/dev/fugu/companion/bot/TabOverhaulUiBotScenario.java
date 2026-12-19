package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.tab.TabDetail;
import dev.fugu.companion.client.tab.TabOverlayLayout;
import dev.fugu.companion.client.tab.TabPayEntry;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.fabric.client.tab.TabOverlayController;
import dev.fugu.companion.fabric.client.tab.TabOverlayScreen;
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
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Isolated clientBot verification scenario ({@code tab-overhaul-ui}) for B-215R TAB reintegration
 * Phase 1 ({@code /pay} does not exist yet).
 *
 * <p>Captures 4 screenshots:
 * <ol>
 *   <li>{@code 01-vanilla-tab.png} — normal TAB 6-column list (Jukebox chip coexistence check)
 *   <li>{@code 02-tab-overlay-open.png} — Alt-hold equivalent {@link TabOverlayScreen} (MC UI v2)
 *   <li>{@code 03-tab-overlay-detail.png} — row hover/pin detail fetched over {@code fugu:tab_s2c}
 *   <li>{@code 04-tab-overlay-pay-hidden.png} — detail with the pay entry hidden/disabled (Phase 1)
 * </ol>
 */
public final class TabOverhaulUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_000L;
    private static final int EXPECTED_SHOTS = 4;

    private enum Phase {
        WAIT_JOIN,
        HOLD_VANILLA_TAB,
        SHOT_VANILLA_TAB,
        OPEN_OVERLAY,
        SHOT_OVERLAY_OPEN,
        SELECT_ROW_AND_WAIT_DETAIL,
        SHOT_OVERLAY_DETAIL,
        VERIFY_PAY_HIDDEN,
        SHOT_OVERLAY_PAY_HIDDEN,
        CLEANUP,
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
    private int failFlushTicks;
    private boolean finished;
    private TabOverlayScreen overlayScreen;
    private String detailTargetName = "";
    private int detailLineCount;

    public TabOverhaulUiBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks > 0) {
            failFlushTicks--;
            if (failFlushTicks == 0) {
                shutdownClient(client);
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw shotErr;
            }
            if (screenshotInFlight.get()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                Screen active = client.gui != null ? client.gui.screen() : null;
                String screenName = active == null ? "null" : active.getClass().getName();
                throw new IllegalStateException(
                        "Hard timeout exceeded at phase=" + phase + " screen=" + screenName);
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished) {
            failAndStop(client, new IllegalStateException("Disconnected unexpectedly at " + phase));
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case HOLD_VANILLA_TAB -> tickHoldVanillaTab(client);
            case SHOT_VANILLA_TAB -> tickShotVanillaTab(client, now);
            case OPEN_OVERLAY -> tickOpenOverlay(client);
            case SHOT_OVERLAY_OPEN -> tickShotOverlayOpen(client, now);
            case SELECT_ROW_AND_WAIT_DETAIL -> tickSelectRowAndWaitDetail(client);
            case SHOT_OVERLAY_DETAIL -> tickShotOverlayDetail(client, now);
            case VERIFY_PAY_HIDDEN -> tickVerifyPayHidden(client);
            case SHOT_OVERLAY_PAY_HIDDEN -> tickShotOverlayPayHidden(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearClientChat(client);
        clearVanillaToasts(client);
        recordPass("join_world", "Joined as " + player.getGameProfile().name(), now);
        tickWait = 15;
        phase = Phase.HOLD_VANILLA_TAB;
    }

    private void tickHoldVanillaTab(Minecraft client) {
        client.options.keyPlayerList.setDown(true);
        tickWait = 6;
        phase = Phase.SHOT_VANILLA_TAB;
    }

    private void tickShotVanillaTab(Minecraft client, long now) {
        captureScreenshot(client, "01-vanilla-tab.png");
        client.options.keyPlayerList.setDown(false);
        recordPass("01_vanilla_tab", "Captured normal TAB list with Jukebox chip hook active", now);
        tickWait = 5;
        phase = Phase.OPEN_OVERLAY;
    }

    private void tickOpenOverlay(Minecraft client) {
        overlayScreen = TabOverlayController.openOverlayForBot(client);
        if (overlayScreen == null || client.gui.screen() != overlayScreen) {
            throw new IllegalStateException("Failed to open TabOverlayScreen");
        }
        subTicks = 0;
        tickWait = 6;
        phase = Phase.SHOT_OVERLAY_OPEN;
    }

    private void tickShotOverlayOpen(Minecraft client, long now) {
        requireOverlayScreen(client);
        TabOverlayLayout.UnifiedLayout layout = overlayScreen.layoutForBot();
        if (layout == null || layout.window().isEmpty()) {
            throw new IllegalStateException("Unified MC UI v2 TabOverlayLayout was not computed");
        }
        int rowCount = overlayScreen.capturedRowsForBot().size();
        if (rowCount <= 0) {
            throw new IllegalStateException("Expected >=1 rendered player card in unified TAB list");
        }
        captureScreenshot(client, "02-tab-overlay-open.png");
        recordPass(
                "02_tab_overlay_open",
                "Opened unified MC UI v2 TabOverlayScreen (wide="
                        + layout.wide()
                        + ", rows="
                        + rowCount
                        + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SELECT_ROW_AND_WAIT_DETAIL;
    }

    private void tickSelectRowAndWaitDetail(Minecraft client) {
        requireOverlayScreen(client);
        TabOverlayState state = TabOverlayController.state();
        if (state.pinnedId() == null) {
            List<TabRowRect> rows = overlayScreen.capturedRowsForBot();
            if (!rows.isEmpty()) {
                TabRowRect target = pickTargetRow(client, rows);
                state.togglePin(target.id(), target.plainName(), System.currentTimeMillis());
            } else if (client.player != null) {
                state.togglePin(
                        client.player.getUUID(),
                        client.player.getGameProfile().name(),
                        System.currentTimeMillis());
            }
        }
        TabDetail detail = state.detail();
        if (detail == null) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Timed out waiting for FGT1 detail response over fugu:tab_s2c");
            }
            return;
        }
        detailTargetName = detail.name();
        detailLineCount = state.lines(System.currentTimeMillis()).size();
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SHOT_OVERLAY_DETAIL;
    }

    private void tickShotOverlayDetail(Minecraft client, long now) {
        requireOverlayScreen(client);
        captureScreenshot(client, "03-tab-overlay-detail.png");
        recordPass(
                "03_tab_overlay_detail",
                "Loaded detail via fugu:tab_s2c for "
                        + detailTargetName
                        + " (lines="
                        + detailLineCount
                        + ")",
                now);
        tickWait = 3;
        phase = Phase.VERIFY_PAY_HIDDEN;
    }

    private void tickVerifyPayHidden(Minecraft client) {
        requireOverlayScreen(client);
        // Phase 1 (B-215R): /pay does not exist yet. Entering pay mode must be a no-op and the
        // pay entry must stay unavailable (no pay button, no pay input, no FGT1|pay send).
        overlayScreen.enterPayModeForBot("1250");
        TabOverlayState state = TabOverlayController.state();
        if (state.payUsable() || state.payCommandAvailable()) {
            throw new IllegalStateException("Pay must stay unavailable in Phase 1 (B-215R)");
        }
        long now = System.currentTimeMillis();
        TabOverlayState.PayAttempt attempt = state.payAttempt("1250", now);
        if (attempt.sent() || attempt.request() != null) {
            throw new IllegalStateException(
                    "Phase 1 payAttempt must never build a PayRequest (FGT1|pay)");
        }
        if (!TabPayEntry.UNAVAILABLE_NOTE.equals(attempt.message())) {
            throw new IllegalStateException(
                    "Phase 1 payAttempt must report the unavailable note, got: " + attempt.message());
        }
        if (state.payInFlight(now)) {
            throw new IllegalStateException(
                    "Phase 1 payAttempt must not issue a nonce (pay in-flight must stay empty)");
        }
        tickWait = 4;
        phase = Phase.SHOT_OVERLAY_PAY_HIDDEN;
    }

    private void tickShotOverlayPayHidden(Minecraft client, long now) {
        requireOverlayScreen(client);
        TabOverlayLayout.UnifiedLayout layout = overlayScreen.layoutForBot();
        if (layout == null || layout.payMode() || !layout.payInput().isEmpty()) {
            throw new IllegalStateException(
                    "Pay input must stay hidden in Phase 1 (B-215R)");
        }
        captureScreenshot(client, "04-tab-overlay-pay-hidden.png");
        recordPass(
                "04_tab_overlay_pay_hidden",
                "Pay entry hidden/disabled in Phase 1 (no pay input mode)",
                now);
        tickWait = 3;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        client.options.keyPlayerList.setDown(false);
        TabOverlayController.closeOverlayForBot(client);
        closeCurrentScreen(client);
        tickWait = 3;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() <= MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass("cleanup_and_verify", "All 4 screenshots verified (>10KB)", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static TabRowRect pickTargetRow(Minecraft client, List<TabRowRect> rows) {
        if (client.player != null) {
            for (TabRowRect row : rows) {
                if (!row.id().equals(client.player.getUUID())) {
                    return row;
                }
            }
        }
        return rows.get(0);
    }

    private void requireOverlayScreen(Minecraft client) {
        if (!(client.gui.screen() instanceof TabOverlayScreen)) {
            throw new IllegalStateException(
                    "Expected TabOverlayScreen, actual="
                            + (client.gui.screen() == null
                                    ? "null"
                                    : client.gui.screen().getClass().getSimpleName()));
        }
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        clearClientChat(client);
        clearVanillaToasts(client);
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
                                new ScreenshotRecord(
                                        fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot tab-overhaul-ui failed at phase={}: {}", phase, msg, t);
        try {
            if (client != null && client.options != null) {
                client.options.keyPlayerList.setDown(false);
            }
            TabOverlayController.closeOverlayForBot(client);
            closeCurrentScreen(client);
        } catch (Throwable ignored) {
        }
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

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        if (client == null || client.gui == null) {
            return false;
        }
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
        sb.append("  \"scenario\": \"").append(esc(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(esc(status)).append("\",\n");
        sb.append("  \"user\": \"").append(esc(user)).append("\",\n");
        sb.append("  \"target\": \"").append(esc(host + ":" + port)).append("\",\n");
        sb.append("  \"detailTarget\": \"").append(esc(detailTargetName)).append("\",\n");
        sb.append("  \"detailLines\": ").append(detailLineCount).append(",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + esc(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult s = stepResults.get(i);
            sb.append("    { \"name\": \"").append(esc(s.name()))
                    .append("\", \"status\": \"").append(esc(s.status()))
                    .append("\", \"detail\": \"").append(esc(s.detail()))
                    .append("\", \"durationMs\": ").append(s.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord r = screenshots.get(i);
            sb.append("    { \"name\": \"").append(esc(r.name()))
                    .append("\", \"path\": \"").append(esc(r.path()))
                    .append("\", \"bytes\": ").append(r.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
