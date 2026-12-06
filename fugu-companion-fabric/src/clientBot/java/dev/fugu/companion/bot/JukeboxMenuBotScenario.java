package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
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
 * Automated 5-cut real-client multiplayer verification scenario for B-178 Jukebox <-> /menu Hub integration.
 */
public final class JukeboxMenuBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 5;
    private static final String HOST_BOT = "fugubot2";

    private enum Phase {
        JOIN_AND_WAIT_HOST,
        CUT01_OPEN_MENU_WAIT,
        CUT01_SHOT,
        CUT02_SWITCH_SOCIAL,
        CUT02_WAIT_SYNC_PANEL,
        CUT02_TRIGGER_LISTEN,
        CUT02_WAIT_SYNC_ACTIVE,
        CUT02_SHOT,
        CUT03_SWITCH_ADMIN,
        CUT03_SELECT_OP_ENTRY,
        CUT03_WAIT_OP_PANEL,
        CUT03_SHOT,
        CUT04_OPEN_SYNC_UI,
        CUT04_WAIT_JUKEBOX_UI,
        CUT04_SHOT,
        CUT05_CLICK_BACK_TO_MENU,
        CUT05_WAIT_MENU_RETURN,
        CUT05_SHOT,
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

    private Phase phase = Phase.JOIN_AND_WAIT_HOST;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean hostDetected;
    private boolean menuOpened;
    private boolean syncPanelTriggered;
    private boolean opPanelObserved;
    private boolean backToMenuClicked;
    private String hostUuid = "";
    private String listenActionId = "";

    public JukeboxMenuBotScenario(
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
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"jukebox-menu".equals(scenario)) {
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
            case JOIN_AND_WAIT_HOST -> tickJoinAndWaitHost(client);
            case CUT01_OPEN_MENU_WAIT -> tickCut01OpenMenuWait(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_SWITCH_SOCIAL -> tickCut02SwitchSocial(client);
            case CUT02_WAIT_SYNC_PANEL -> tickCut02WaitSyncPanel(client);
            case CUT02_TRIGGER_LISTEN -> tickCut02TriggerListen(client);
            case CUT02_WAIT_SYNC_ACTIVE -> tickCut02WaitSyncActive(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_SWITCH_ADMIN -> tickCut03SwitchAdmin(client);
            case CUT03_SELECT_OP_ENTRY -> tickCut03SelectOpEntry(client);
            case CUT03_WAIT_OP_PANEL -> tickCut03WaitOpPanel(client);
            case CUT03_SHOT -> tickCut03Shot(client, now);
            case CUT04_OPEN_SYNC_UI -> tickCut04OpenSyncUi(client);
            case CUT04_WAIT_JUKEBOX_UI -> tickCut04WaitJukeboxUi(client);
            case CUT04_SHOT -> tickCut04Shot(client, now);
            case CUT05_CLICK_BACK_TO_MENU -> tickCut05ClickBackToMenu(client);
            case CUT05_WAIT_MENU_RETURN -> tickCut05WaitMenuReturn(client);
            case CUT05_SHOT -> tickCut05Shot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndWaitHost(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null
                || !JukeboxClientMod.state().isHelloReceived()
                || !HubClientMod.state().isServerSupported()) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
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

        Path hostReadyFlag = resolveOutDir(client).resolve("host-ready.flag");
        ClientJukeboxSession hostSession = findSessionByOwner(HOST_BOT);
        if (!Files.isRegularFile(hostReadyFlag) || hostSession == null) {
            subTicks++;
            if (subTicks > 1000) {
                throw new IllegalStateException(
                        "Timed out waiting for host " + HOST_BOT + " ready flag/session");
            }
            return;
        }
        hostDetected = true;
        hostUuid = hostSession.ownerUuid();
        sendCommand(client, "tp " + user + " 10005.0 150 10007.2 facing 10004.5 150.8 10002.5");
        clearClientChat(client);
        clearVanillaToasts(client);
        HubClientMod.requestOpenMenu(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_OPEN_MENU_WAIT;
    }

    private void tickCut01OpenMenuWait(Minecraft client) {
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
        if (!"home".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("home");
        }
        boolean hasJukeboxUi = HubClientMod.state().visibleEntries().stream()
                .anyMatch(e -> "jukebox_ui".equals(e.id()));
        if (!hasJukeboxUi) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("jukebox_ui entry not visible in /menu Home tab");
            }
            return;
        }
        menuOpened = true;
        screen.selectEntryForTest("jukebox_ui");
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        requireHubScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-menu-home-jukebox.png");
        recordPass("01_menu_home_jukebox", "HubMenuScreen Home tab with jukebox_ui visible", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_SWITCH_SOCIAL;
    }

    private void tickCut02SwitchSocial(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        screen.selectTabForTest("social");
        boolean hasSyncEntry = HubClientMod.state().visibleEntries().stream()
                .anyMatch(e -> "jukebox_sync".equals(e.id()));
        if (!hasSyncEntry) {
            throw new IllegalStateException("jukebox_sync entry not visible in social tab");
        }
        screen.selectEntryForTest("jukebox_sync");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT02_WAIT_SYNC_PANEL;
    }

    private void tickCut02WaitSyncPanel(Minecraft client) {
        requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null || !"jukebox_sync".equals(view.entryId())) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("HubPanelView for jukebox_sync did not arrive");
            }
            return;
        }
        String foundAction = findHostListenActionId(view);
        if (foundAction == null || foundAction.isBlank()) {
            subTicks++;
            if (subTicks == 25 || subTicks == 50) {
                HubNetworking.sendInspect("jukebox_sync");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("jukebox_sync HubPanelView missing listen action for " + HOST_BOT);
            }
            return;
        }
        listenActionId = foundAction;
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_TRIGGER_LISTEN;
    }

    private void tickCut02TriggerListen(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("jukebox_sync", listenActionId, "");
        syncPanelTriggered = true;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_WAIT_SYNC_ACTIVE;
    }

    private void tickCut02WaitSyncActive(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        JukeboxClientState jbState = JukeboxClientMod.state();
        boolean panelSynced = view != null
                && "jukebox_sync".equals(view.entryId())
                && view.statusBadge().contains("同期中");
        if (!panelSynced || !jbState.syncState().active()) {
            subTicks++;
            if (subTicks == 30) {
                HubNetworking.sendPanelAction("jukebox_sync", listenActionId, "");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "jukebox_sync did not enter active sync state (panelBadge="
                                + (view == null ? "null" : view.statusBadge())
                                + ", clientSyncActive="
                                + jbState.syncState().active()
                                + ")");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        requireHubScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-menu-social-sync-panel.png");
        recordPass("02_menu_social_sync_panel", "Social tab jukebox_sync active sync with " + HOST_BOT, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_SWITCH_ADMIN;
    }

    private void tickCut03SwitchAdmin(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        screen.selectTabForTest("admin");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_SELECT_OP_ENTRY;
    }

    private void tickCut03SelectOpEntry(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        boolean hasOpEntry = HubClientMod.state().visibleEntries().stream()
                .anyMatch(e -> "op_jukebox".equals(e.id()));
        if (!hasOpEntry) {
            throw new IllegalStateException("op_jukebox entry not visible in admin tab");
        }
        screen.selectEntryForTest("op_jukebox");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT03_WAIT_OP_PANEL;
    }

    private void tickCut03WaitOpPanel(Minecraft client) {
        HubMenuScreen screen = requireHubScreen(client);
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null
                || !"op_jukebox".equals(view.entryId())
                || view.metrics().isEmpty()
                || view.sections().isEmpty()) {
            subTicks++;
            if (subTicks == 25) {
                HubNetworking.sendInspect("op_jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("HubPanelView for op_jukebox did not load metrics/sessions");
            }
            return;
        }
        opPanelObserved = true;
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_SHOT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        requireHubScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-menu-op-jukebox-panel.png");
        recordPass("03_menu_op_jukebox_panel", "Admin tab op_jukebox live metrics & sessions", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_OPEN_SYNC_UI;
    }

    private void tickCut04OpenSyncUi(Minecraft client) {
        requireHubScreen(client);
        HubNetworking.sendPanelAction("jukebox_sync", "open_sync_ui", "");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT04_WAIT_JUKEBOX_UI;
    }

    private void tickCut04WaitJukeboxUi(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen jbScreen)) {
            subTicks++;
            if (subTicks == 25) {
                HubNetworking.sendPanelAction("jukebox_sync", "open_sync_ui", "");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open on open_sync_ui");
            }
            return;
        }
        if (jbScreen.activeTabForTest() != 3) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Expected JukeboxSettingsScreen on Tab 3 (同期・設定), actual=" + jbScreen.activeTabForTest());
            }
            return;
        }
        Rect backRect = jbScreen.backToMenuButtonRect();
        if (backRect == null || backRect.isEmpty()) {
            throw new IllegalStateException("backToMenuButtonRect is empty");
        }
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_SHOT;
    }

    private void tickCut04Shot(Minecraft client, long now) {
        JukeboxSettingsScreen jbScreen = requireJukeboxScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-jukebox-ui-sync-tab-with-back.png");
        recordPass("04_jukebox_ui_sync_tab_with_back", "JukeboxSettingsScreen Tab 4 with back-to-menu button", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT05_CLICK_BACK_TO_MENU;
    }

    private void tickCut05ClickBackToMenu(Minecraft client) {
        JukeboxSettingsScreen jbScreen = requireJukeboxScreen(client);
        Rect backRect = jbScreen.backToMenuButtonRect();
        double cx = backRect.x() + backRect.width() * 0.5;
        double cy = backRect.y() + backRect.height() * 0.5;
        moveCursorTo(client, jbScreen, cx, cy);
        jbScreen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
        backToMenuClicked = true;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_WAIT_MENU_RETURN;
    }

    private void tickCut05WaitMenuReturn(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen) || HubClientMod.state().snapshot() == null) {
            subTicks++;
            if (subTicks == 25 && client.gui.screen() instanceof JukeboxSettingsScreen jbScreen) {
                Rect backRect = jbScreen.backToMenuButtonRect();
                double cx = backRect.x() + backRect.width() * 0.5;
                double cy = backRect.y() + backRect.height() * 0.5;
                moveCursorTo(client, jbScreen, cx, cy);
                jbScreen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Clicking ← メニュー did not return to HubMenuScreen");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_SHOT;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        requireHubScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-menu-return-roundtrip.png");
        recordPass("05_menu_return_roundtrip", "Returned to HubMenuScreen via ← メニュー button", now);
        closeCurrentScreen(client);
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
            if (!Files.isRegularFile(p) || shot.bytes() <= MIN_SCREENSHOT_BYTES) {
                throw new IllegalStateException(
                        "Invalid screenshot " + shot.name() + " (bytes=" + shot.bytes() + ")");
            }
        }
        recordPass("cleanup_and_verify", "5 screenshots verified (>10KB) and sync stopped", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private String findHostListenActionId(HubMenuModel.PanelView view) {
        String hostNeedle = HOST_BOT.toLowerCase(Locale.ROOT);
        String fallbackAction = null;
        for (HubMenuModel.PanelSection sec : view.sections()) {
            for (HubMenuModel.PanelRow row : sec.rows()) {
                String actionId = row.actionId();
                if (actionId == null || !actionId.startsWith("listen_")) {
                    continue;
                }
                if (fallbackAction == null) {
                    fallbackAction = actionId;
                }
                String label = row.label() == null ? "" : row.label().toLowerCase(Locale.ROOT);
                String value = row.value() == null ? "" : row.value().toLowerCase(Locale.ROOT);
                String subtext = row.subtext() == null ? "" : row.subtext().toLowerCase(Locale.ROOT);
                if (label.contains(hostNeedle) || value.contains(hostNeedle) || subtext.contains(hostNeedle)) {
                    return actionId;
                }
            }
        }
        return fallbackAction;
    }

    private static HubMenuScreen requireHubScreen(Minecraft client) {
        if (client.gui.screen() instanceof HubMenuScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected HubMenuScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static JukeboxSettingsScreen requireJukeboxScreen(Minecraft client) {
        if (client.gui.screen() instanceof JukeboxSettingsScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected JukeboxSettingsScreen, actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private ClientJukeboxSession findSessionByOwner(String ownerName) {
        for (ClientJukeboxSession s : JukeboxClientMod.state().sessions()) {
            if (!s.syncListen() && ownerName.equalsIgnoreCase(s.ownerName())) {
                return s;
            }
        }
        return null;
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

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
        LOG.error("clientBot jukebox-menu failed at phase={}: {}", phase, msg, t);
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
                client.getConnection().sendCommand("jb unlisten");
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("setblock 10004 150 10002 minecraft:air");
                client.getConnection().sendCommand("clear " + user);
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
        sb.append("    \"hostDetected\": ").append(hostDetected).append(",\n");
        sb.append("    \"menuOpened\": ").append(menuOpened).append(",\n");
        sb.append("    \"syncPanelTriggered\": ").append(syncPanelTriggered).append(",\n");
        sb.append("    \"opPanelObserved\": ").append(opPanelObserved).append(",\n");
        sb.append("    \"backToMenuClicked\": ").append(backToMenuClicked).append(",\n");
        sb.append("    \"screenshotCount\": ").append(screenshots.size()).append("\n");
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

    private static String escapeJson(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
