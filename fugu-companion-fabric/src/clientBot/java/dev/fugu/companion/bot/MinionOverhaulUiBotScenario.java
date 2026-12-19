package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL verification scenario for B-302 minion overhaul (V-14 subset):
 * opens {@code /menu} -> economy tab -> {@code minionsell} inline panel and photographs the
 * DEFAULT-OFF panel. With {@code minion-overhaul.panel-actions-enabled=false} (bundled
 * default) {@code MinionHubPanelProvider} renders the legacy view: metrics
 * (自動売却/売却額/日次上限/買取レート), the single 設定と本日の状況 section, and only the
 * legacy actions (toggle_on/toggle_off, plus OP run_now). No overhaul token actions
 * ({@code up_/sl_/mt_/cl_} + 26 chars) may be visible, and a forged token action must be
 * rejected with 「新規操作は現在無効です」 and no side effect.
 *
 * <p>Requires the verify slot FuguMinionBridge config to keep every
 * {@code minion-overhaul.*-enabled} flag false; enabling panel actions makes the CUT01
 * assertions fail by design (that configuration belongs to the separate V-14 enablement run).
 */
public final class MinionOverhaulUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 2;
    private static final Pattern TOKEN_ACTION_ID = Pattern.compile("^(up|sl|mt|cl)_[a-z2-7]{26}$");
    private static final String FORGED_TOKEN_ACTION = "up_" + "a".repeat(26);

    private enum Phase {
        JOIN_AND_PREPARE,
        OPEN_MENU_WAIT,
        WAIT_PANEL,
        PANEL_SHOT,
        FORGED_TOKEN_ACT,
        FORGED_TOKEN_WAIT,
        FORGED_TOKEN_SHOT,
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

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int hubWaitTicks;
    private int combatWaitTicks;
    private int lifeWaitTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private int overlayQuietTicks = 0;
    private String panelSummary = "";

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public MinionOverhaulUiBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (client.gui != null && client.gui.overlay() != null) {
                overlayQuietTicks = 0;
                return;
            }
            overlayQuietTicks = Math.min(overlayQuietTicks + 1, 10_000);
            if (overlayQuietTicks < 12) {
                return;
            }
            if (!"minion-overhaul-ui".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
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
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case OPEN_MENU_WAIT -> tickOpenMenuWait(client);
            case WAIT_PANEL -> tickWaitPanel(client);
            case PANEL_SHOT -> tickPanelShot(client, now);
            case FORGED_TOKEN_ACT -> tickForgedTokenAct(client);
            case FORGED_TOKEN_WAIT -> tickForgedTokenWait(client);
            case FORGED_TOKEN_SHOT -> tickForgedTokenShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null) {
            return;
        }
        if (!HubClientMod.state().isServerSupported()) {
            hubWaitTicks++;
            if (hubWaitTicks == 15 || hubWaitTicks == 45 || hubWaitTicks == 90) {
                HubNetworking.sendHello();
            }
            if (hubWaitTicks > 300) {
                throw new IllegalStateException(
                        "HubClientMod did not complete handshake with fugu-command-hub within 300 ticks");
            }
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && combatWaitTicks < 40) {
            combatWaitTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                lifeWaitTicks = 0;
            }
            lifeWaitTicks++;
            if (lifeWaitTicks > 40) {
                throw new IllegalStateException("Failed to ensure LIFE mode on join");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);

        clearClientChat(client);
        clearVanillaToasts(client);
        HubClientMod.requestOpenMenu(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.OPEN_MENU_WAIT;
    }

    private void tickOpenMenuWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen) || HubClientMod.state().snapshot() == null) {
            subTicks++;
            if (subTicks == 20 || subTicks == 45) {
                HubClientMod.requestOpenMenu(client);
            }
            if (subTicks > 100) {
                throw new IllegalStateException("HubMenuScreen did not open on requestOpenMenu");
            }
            return;
        }
        if (!"economy".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("economy");
        }
        boolean hasMinionsell =
                HubClientMod.state().visibleEntries().stream().anyMatch(e -> "minionsell".equals(e.id()));
        if (!hasMinionsell) {
            subTicks++;
            if (subTicks > 40) {
                String visible =
                        String.join(
                                ",",
                                HubClientMod.state().visibleEntries().stream().map(e -> e.id()).toList());
                throw new IllegalStateException(
                        "minionsell entry not visible in /menu economy tab (activeTab="
                                + HubClientMod.state().activeTab()
                                + ", visible="
                                + visible
                                + ")");
            }
            return;
        }
        screen.selectEntryForTest("minionsell");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WAIT_PANEL;
    }

    private void tickWaitPanel(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null
                || !"minionsell".equals(view.entryId())
                || view.sections().isEmpty()
                || view.actions().isEmpty()) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                HubNetworking.sendInspect("minionsell");
            }
            if (subTicks > 90) {
                throw new IllegalStateException("HubPanelView for minionsell did not load sections/actions");
            }
            return;
        }
        panelSummary = analyzeLegacyDefaultOffPanel(view);
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.PANEL_SHOT;
    }

    /**
     * Default-OFF shape of {@code MinionHubPanelProvider.buildView}: legacy metrics and the
     * single status section only, legacy action ids only, and the configured autosell
     * interval row. Any overhaul token action or overhaul-only metric/section means the
     * panel-actions flag is NOT at its bundled default false.
     */
    private static String analyzeLegacyDefaultOffPanel(HubMenuModel.PanelView view) {
        List<String> metricLabels = view.metrics().stream().map(m -> m.label()).toList();
        List<String> headings = view.sections().stream().map(s -> s.heading()).toList();
        List<String> actionIds = view.actions().stream().map(a -> a.id()).toList();
        List<String> tokenActions =
                actionIds.stream().filter(id -> TOKEN_ACTION_ID.matcher(id).matches()).toList();
        String intervalValue = "";
        for (HubMenuModel.PanelSection section : view.sections()) {
            for (HubMenuModel.PanelRow row : section.rows()) {
                if ("実行間隔".equals(row.label())) {
                    intervalValue = row.value();
                }
            }
        }
        String summary =
                "entry="
                        + view.entryId()
                        + " title="
                        + view.title()
                        + " metrics="
                        + metricLabels
                        + " sections="
                        + headings
                        + " interval="
                        + intervalValue
                        + " actions="
                        + actionIds
                        + " tokenActions="
                        + tokenActions.size();
        if (!tokenActions.isEmpty()) {
            throw new IllegalStateException(
                    "Overhaul token actions visible while panel-actions defaults OFF: " + summary);
        }
        if (!metricLabels.contains("買取レート") || metricLabels.contains("受取待ち")) {
            throw new IllegalStateException(
                    "Expected legacy metrics (買取レート, no 受取待ち) while overhaul defaults OFF: " + summary);
        }
        if (headings.size() != 1 || !"設定と本日の状況".equals(headings.get(0))) {
            throw new IllegalStateException(
                    "Expected single legacy section 設定と本日の状況 while overhaul defaults OFF: " + summary);
        }
        if (!actionIds.contains("toggle_on") || !actionIds.contains("toggle_off")) {
            throw new IllegalStateException("Legacy toggle actions missing from minionsell panel: " + summary);
        }
        if (!"5分ごと".equals(intervalValue)) {
            throw new IllegalStateException(
                    "Expected default autosell interval row 5分ごと (interval-minutes=5): " + summary);
        }
        return summary;
    }

    private void tickPanelShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "01-minionsell-default-off.png");
        recordPass(
                "01_minionsell_default_off_panel",
                "HubMenuScreen economy tab minionsell legacy panel; " + panelSummary,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FORGED_TOKEN_ACT;
    }

    private void tickForgedTokenAct(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("minionsell", FORGED_TOKEN_ACTION, "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.FORGED_TOKEN_WAIT;
    }

    private void tickForgedTokenWait(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        String notice = view == null ? "" : view.notice();
        if (view == null || !"minionsell".equals(view.entryId()) || !notice.contains("新規操作は現在無効です")) {
            subTicks++;
            if (subTicks == 25) {
                HubNetworking.sendPanelAction("minionsell", FORGED_TOKEN_ACTION, "");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Forged overhaul token was not rejected with 新規操作は現在無効です (notice=" + notice + ")");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FORGED_TOKEN_SHOT;
    }

    private void tickForgedTokenShot(Minecraft client, long now) {
        requireHubScreen(client);
        captureScreenshot(client, "02-minionsell-forged-token-rejected.png");
        recordPass(
                "02_forged_token_rejected",
                "Forged token action "
                        + FORGED_TOKEN_ACTION
                        + " rejected while panel-actions defaults OFF (notice=新規操作は現在無効です)",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        bestEffortCleanup(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        if (screenshots.size() != EXPECTED_SHOTS) {
            throw new IllegalStateException(
                    "Expected " + EXPECTED_SHOTS + " screenshots, got " + screenshots.size());
        }
        for (ScreenshotRecord shot : screenshots) {
            Path p = Path.of(shot.path());
            if (!Files.isRegularFile(p) || shot.bytes() < MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass("cleanup_and_verify", "Both minionsell screenshots verified (>=10KB) and cleanup sent", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static HubMenuScreen requireHubScreen(Minecraft client) {
        if (client.gui.screen() instanceof HubMenuScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected HubMenuScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private boolean acceptPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button acceptBtn = null;
        Button fallbackNonDecline = null;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                boolean isDecline =
                        label.contains("いいえ")
                                || label.contains("拒否")
                                || label.equals("no")
                                || label.contains("decline")
                                || label.contains("キャンセル")
                                || label.contains("cancel")
                                || label.contains("disconnect")
                                || label.contains("切断");
                if (isDecline) {
                    continue;
                }
                if (fallbackNonDecline == null) {
                    fallbackNonDecline = button;
                }
                if (label.contains("はい")
                        || label.contains("yes")
                        || label.contains("proceed")
                        || label.contains("accept")
                        || label.contains("承諾")
                        || label.contains("同意")) {
                    acceptBtn = button;
                    break;
                }
            }
        }
        Button chosen = acceptBtn != null ? acceptBtn : fallbackNonDecline;
        if (chosen != null) {
            double cx = chosen.getX() + chosen.getWidth() * 0.5;
            double cy = chosen.getY() + chosen.getHeight() * 0.5;
            LOG.info("Accepting PackConfirmScreen resource pack via button: {}", chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            tickWait = Math.max(tickWait, 130);
            return true;
        }
        return false;
    }

    private static void moveCursorTo(Minecraft client, Screen screen, double guiX, double guiY) {
        if (client == null || screen == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {
                mouseXposField = null;
                mouseYposField = null;
            }
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot minion-overhaul-ui failed at phase={}: {}", phase, msg, t);
        bestEffortCleanup(client);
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
        try {
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write done.flag", ex);
        }
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                // Restore the autosell toggle to OFF (this scenario never turns it on).
                client.getConnection().sendCommand("minionsell off");
            }
        } catch (Throwable ignored) {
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

    private void captureScreenshot(Minecraft client, String fileName) {
        if (client.gui != null && client.gui.overlay() != null) {
            throw new IllegalStateException("Overlay active during screenshot " + fileName);
        }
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

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("    \"panelSummary\": \"").append(escapeJson(panelSummary)).append("\"\n");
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
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 16);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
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
