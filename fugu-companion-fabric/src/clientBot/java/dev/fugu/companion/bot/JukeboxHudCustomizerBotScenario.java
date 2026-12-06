package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.jukebox.JukeboxHudStyle;
import dev.fugu.companion.client.jukebox.JukeboxUiLabels;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.hub.HubNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNetworking;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.jukebox.JukeboxSettingsScreen;
import dev.fugu.companion.fabric.hub.HubMenuModel;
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
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 6-cut real-client verification scenario for customizable Jukebox HUD styles, editor,
 * /menu Settings integration, and /jb Tab 4 integration.
 */
public final class JukeboxHudCustomizerBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 7;
    private static final BlockPos PLACED_JB_POS = new BlockPos(10000, 150, 9997);

    private enum Phase {
        JOIN_AND_PREPARE,
        WAIT_ARENA_AND_LIBRARY,
        CUT01_OPEN_MENU_SETTINGS,
        CUT01_WAIT_HUD_PANEL,
        CUT01_SHOT,
        CUT02_OPEN_HUD_EDITOR,
        CUT02_WAIT_EDITOR_AND_DRAG,
        CUT02_SHOT,
        CUT03_REGISTER_JB,
        CUT03_WAIT_REGISTER_JB,
        CUT03_START_PLAYBACK,
        CUT03_WAIT_PLAYING,
        CUT03_SHOT_WOOD,
        CUT04_SHOT_GLASS,
        CUT05_SHOT_COMPACT,
        CUT06_SHOT_SLIM,
        CUT07_OPEN_JB_SYNC,
        CUT07_WAIT_JB_SYNC,
        CUT07_SHOT,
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
    private boolean finished;
    private int failFlushTicks = -1;
    private boolean lifeModeSent;
    private boolean arenaCmdsSent;
    private String chosenTrackId = "";

    public JukeboxHudCustomizerBotScenario(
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
            if (!"jukebox-hud-customizer".equals(scenario)) {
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
            case WAIT_ARENA_AND_LIBRARY -> tickWaitArenaAndLibrary(client);
            case CUT01_OPEN_MENU_SETTINGS -> tickCut01OpenMenuSettings(client);
            case CUT01_WAIT_HUD_PANEL -> tickCut01WaitHudPanel(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_OPEN_HUD_EDITOR -> tickCut02OpenHudEditor(client);
            case CUT02_WAIT_EDITOR_AND_DRAG -> tickCut02WaitEditorAndDrag(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_REGISTER_JB -> tickCut03RegisterJb(client);
            case CUT03_WAIT_REGISTER_JB -> tickCut03WaitRegisterJb(client);
            case CUT03_START_PLAYBACK -> tickCut03StartPlayback(client);
            case CUT03_WAIT_PLAYING -> tickCut03WaitPlaying(client);
            case CUT03_SHOT_WOOD -> tickCut03ShotWood(client, now);
            case CUT04_SHOT_GLASS -> tickCut04ShotGlass(client, now);
            case CUT05_SHOT_COMPACT -> tickCut05ShotCompact(client, now);
            case CUT06_SHOT_SLIM -> tickCut06ShotSlim(client, now);
            case CUT07_OPEN_JB_SYNC -> tickCut07OpenJbSync(client);
            case CUT07_WAIT_JB_SYNC -> tickCut07WaitJbSync(client);
            case CUT07_SHOT -> tickCut07Shot(client, now);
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
                throw new IllegalStateException("Failed to switch to LIFE mode");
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

        if (!arenaCmdsSent) {
            arenaCmdsSent = true;
            sendCommand(client, "gamemode survival " + user);
            sendCommand(client, "clear " + user);
            sendCommand(client, "forceload add 9990 9990 10010 10010");
            sendCommand(client, "fill 9996 149 9994 10002 149 10002 minecraft:stone");
            sendCommand(client, "fill 9996 150 9994 10002 155 10002 minecraft:air");
            sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            sendCommand(client, "tp " + user + " 10000.5 150 10001.7 facing 10000.5 150.85 9997.5");
            subTicks = 0;
            tickWait = 12;
            phase = Phase.WAIT_ARENA_AND_LIBRARY;
        }
    }

    private void tickWaitArenaAndLibrary(Minecraft client) {
        if (client.level == null || !client.level.getBlockState(PLACED_JB_POS).is(Blocks.JUKEBOX)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "setblock 10000 150 9997 minecraft:jukebox");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Jukebox block did not appear at " + PLACED_JB_POS);
            }
            return;
        }
        // Request library only (avoid premature OPEN_UI S2C racing with Cut 01 HubMenuScreen)
        JukeboxNetworking.sendRequestLibrary(0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT01_OPEN_MENU_SETTINGS;
    }

    private void tickCut01OpenMenuSettings(Minecraft client) {
        closeCurrentScreen(client);
        HubClientMod.requestOpenMenu(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_WAIT_HUD_PANEL;
    }

    private void tickCut01WaitHudPanel(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen) || HubClientMod.state().snapshot() == null) {
            subTicks++;
            if (subTicks == 20) {
                HubClientMod.requestOpenMenu(client);
            }
            if (subTicks > 80) {
                throw new IllegalStateException("HubMenuScreen did not open");
            }
            return;
        }
        if (!"settings".equals(HubClientMod.state().activeTab())) {
            screen.selectTabForTest("settings");
        }
        boolean hasHudLayout = HubClientMod.state().visibleEntries().stream()
                .anyMatch(e -> "hud_layout".equals(e.id()));
        if (!hasHudLayout) {
            throw new IllegalStateException("hud_layout entry missing in settings tab");
        }
        screen.selectEntryForTest("hud");
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        boolean hasOpenAction = view != null
                && "hud".equals(view.entryId())
                && view.actions().stream().anyMatch(a -> "open_hud_editor".equals(a.id()));
        if (!hasOpenAction) {
            subTicks++;
            if (subTicks == 20) {
                HubNetworking.sendInspect("hud");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("hud panel missing open_hud_editor action");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        requireScreen(client, HubMenuScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-menu-settings-hud-editor.png");
        recordPass("01_menu_settings_hud_editor", "/menu settings hud_layout card and open_hud_editor action", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_OPEN_HUD_EDITOR;
    }

    private void tickCut02OpenHudEditor(Minecraft client) {
        requireScreen(client, HubMenuScreen.class);
        closeCurrentScreen(client);
        // Exercise real server -> client routing via /hud editor -> hud_layout_open -> CombatHudLayoutScreen(JUKEBOX_HUD)
        sendCommand(client, "hud editor");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_WAIT_EDITOR_AND_DRAG;
    }

    private void tickCut02WaitEditorAndDrag(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "hud layout");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("CombatHudLayoutScreen did not open via /hud editor");
            }
            return;
        }
        if (editor.selectedPart() != HudPart.JUKEBOX_HUD) {
            throw new IllegalStateException("Expected JUKEBOX_HUD selected, got " + editor.selectedPart());
        }
        ScreenRect jbRect = editor.partRect(HudPart.JUKEBOX_HUD);
        if (jbRect == null) {
            subTicks++;
            if (subTicks > 20) {
                throw new IllegalStateException("CombatHudLayoutScreen did not populate JUKEBOX_HUD rect");
            }
            return;
        }
        assertNoOverlappingWidgets(editor, "CombatHudLayoutScreen (Jukebox Row 3)");
        CombatClientSettings settings = CombatClientSettings.get();
        double startX = jbRect.x() + jbRect.width() * 0.5;
        double startY = jbRect.y() + jbRect.height() * 0.5;
        MouseButtonInfo leftBtn = new MouseButtonInfo(0, 0);
        editor.mouseClicked(new MouseButtonEvent(startX, startY, leftBtn), false);
        editor.mouseDragged(new MouseButtonEvent(startX + 28.0, startY - 12.0, leftBtn), 28.0, -12.0);
        editor.mouseReleased(new MouseButtonEvent(startX + 28.0, startY - 12.0, leftBtn));
        settings.stepHudScale(HudPart.JUKEBOX_HUD, 0.10f);
        if (!settings.jukeboxHudCustomPosition()) {
            throw new IllegalStateException("Dragging JUKEBOX_HUD should enable jukeboxHudCustomPosition");
        }
        moveCursorTo(client, editor, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        requireScreen(client, CombatHudLayoutScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-hud-editor-jukebox-stone.png");
        recordPass("02_hud_editor_jukebox_stone", "Unified HUD editor with Jukebox Row 3 and dragged/scaled stone card", now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT03_REGISTER_JB;
    }

    private void tickCut03RegisterJb(Minecraft client) {
        closeCurrentScreen(client);
        if (client.level == null) {
            return;
        }
        String worldKey = client.level.dimension().identifier().toString();
        JukeboxNetworking.sendInteractJukebox(
                "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT03_WAIT_REGISTER_JB;
    }

    private void tickCut03WaitRegisterJb(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen)) {
            subTicks++;
            if (subTicks == 25 && client.level != null) {
                String worldKey = client.level.dimension().identifier().toString();
                JukeboxNetworking.sendInteractJukebox(
                        "OPEN_UI", worldKey, PLACED_JB_POS.getX(), PLACED_JB_POS.getY(), PLACED_JB_POS.getZ());
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Placed jukebox did not register via OPEN_UI before Cut 03");
            }
            return;
        }
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_START_PLAYBACK;
    }

    private void tickCut03StartPlayback(Minecraft client) {
        closeCurrentScreen(client);
        var tracks = JukeboxClientMod.state().library().tracks();
        if (tracks.isEmpty()) {
            JukeboxNetworking.sendRequestLibrary(0);
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("No library tracks available to start Jukebox playback");
            }
            tickWait = 4;
            return;
        }
        chosenTrackId = tracks.stream()
                .filter(t -> "trk_v2shot01".equals(t.trackId()))
                .map(t -> t.trackId())
                .findFirst()
                .orElse(tracks.get(0).trackId());
        sendCommand(client, "jb play " + chosenTrackId);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_WAIT_PLAYING;
    }

    private void tickCut03WaitPlaying(Minecraft client) {
        ClientJukeboxSession primary = JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state());
        boolean ready =
                primary != null
                        && primary.track() != null
                        && JukeboxClientMod.coverCache().getOrLoad(primary.track().coverHash()) != null
                        && JukeboxClientMod.state().vizBuffer(primary.sessionId()) != null;
        if (!ready) {
            subTicks++;
            if (subTicks == 30 || subTicks == 60) {
                sendCommand(client, "jb play " + chosenTrackId);
            }
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "Jukebox live session/cover/viz did not become ready for track=" + chosenTrackId);
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.WOOD_JUKEBOX);
        settings.setJukeboxHudShowCover(true);
        settings.setJukeboxHudShowVisualizer(true);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.15f, 1.00f, 0.04f, 0.45f));
        settings.setJukeboxHudCustomPosition(true);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.CUT03_SHOT_WOOD;
    }

    private void tickCut03ShotWood(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-hud-style-wood-jukebox.png");
        recordPass("03_hud_style_wood_jukebox", "WOOD_JUKEBOX spruce plank style live in world at 115% scale", now);
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.GLASS_MINIMAL);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.00f, 0.85f, 0.04f, 0.50f));
        settings.setJukeboxHudCustomPosition(true);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT04_SHOT_GLASS;
    }

    private void tickCut04ShotGlass(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-hud-style-glass-minimal.png");
        recordPass("04_hud_style_glass_minimal", "GLASS_MINIMAL neutral charcoal translucent card live in world", now);
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.COMPACT_BAR);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.05f, 0.95f, 0.04f, 0.52f));
        settings.setJukeboxHudCustomPosition(true);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT05_SHOT_COMPACT;
    }

    private void tickCut05ShotCompact(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-hud-style-compact-bar.png");
        recordPass("05_hud_style_compact_bar", "COMPACT_BAR horizontal charcoal bar live in world", now);
        CombatClientSettings settings = CombatClientSettings.get();
        settings.setJukeboxHudStyle(JukeboxHudStyle.SLIM_SEEK);
        settings.setHudLayout(HudPart.JUKEBOX_HUD, new HudPartConfig(1.05f, 0.95f, 0.04f, 0.52f));
        settings.setJukeboxHudCustomPosition(true);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT06_SHOT_SLIM;
    }

    private void tickCut06ShotSlim(Minecraft client, long now) {
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "06-hud-style-slim-seek.png");
        recordPass("06_hud_style_slim_seek", "SLIM_SEEK ultra-slim playback pill live in world", now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT07_OPEN_JB_SYNC;
    }

    private void tickCut07OpenJbSync(Minecraft client) {
        sendCommand(client, "jb ui sync");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_WAIT_JB_SYNC;
    }

    private void tickCut07WaitJbSync(Minecraft client) {
        if (!(client.gui.screen() instanceof JukeboxSettingsScreen jbScreen)) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "jb ui sync");
            }
            if (subTicks > 80) {
                throw new IllegalStateException("JukeboxSettingsScreen did not open via /jb ui sync");
            }
            return;
        }
        if (jbScreen.activeTabForTest() != 3) {
            jbScreen.selectTabForTest(3);
        }
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 4");
        assertButtonVisibleAndInBounds(jbScreen, JukeboxUiLabels.BTN_HUD_EDIT);
        moveCursorTo(client, jbScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_SHOT;
    }

    private void tickCut07Shot(Minecraft client, long now) {
        JukeboxSettingsScreen jbScreen = requireScreen(client, JukeboxSettingsScreen.class);
        clearClientChat(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "07-jukebox-tab4-hud-edit-btn.png");
        jbScreen.selectTabForTest(0);
        assertNoOverlappingWidgets(jbScreen, "JukeboxSettingsScreen Tab 1");
        recordPass("07_jukebox_tab4_hud_edit_btn", "JukeboxSettingsScreen Tab 4 再生バー編集 button & Tab 1 non-overlap", now);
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
        recordPass("cleanup_and_verify", EXPECTED_SHOTS + " screenshots verified (>10KB) and settings reset", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        shutdownClient(client);
    }

    private static <T extends Screen> T requireScreen(Minecraft client, Class<T> type) {
        if (type.isInstance(client.gui.screen())) {
            return type.cast(client.gui.screen());
        }
        throw new IllegalStateException(
                "Expected "
                        + type.getSimpleName()
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static void assertNoOverlappingWidgets(Screen screen, String label) {
        List<AbstractWidget> visible = new ArrayList<>();
        for (AbstractWidget w : Screens.getWidgets(screen)) {
            if (!w.visible) {
                continue;
            }
            if (w.getWidth() <= 0
                    || w.getHeight() <= 0
                    || w.getX() < 0
                    || w.getY() < 0
                    || w.getRight() > screen.width
                    || w.getBottom() > screen.height) {
                throw new IllegalStateException(
                        String.format(
                                Locale.ROOT,
                                "%s widget '%s' out of bounds (%d,%d,%dx%d) screen=(%dx%d)",
                                label,
                                w.getMessage().getString(),
                                w.getX(),
                                w.getY(),
                                w.getWidth(),
                                w.getHeight(),
                                screen.width,
                                screen.height));
            }
            visible.add(w);
        }
        for (int i = 0; i < visible.size(); i++) {
            AbstractWidget a = visible.get(i);
            for (int j = i + 1; j < visible.size(); j++) {
                AbstractWidget b = visible.get(j);
                if (a.getX() < b.getRight()
                        && a.getRight() > b.getX()
                        && a.getY() < b.getBottom()
                        && a.getBottom() > b.getY()) {
                    throw new IllegalStateException(
                            String.format(
                                    Locale.ROOT,
                                    "%s widgets overlap: '%s' (%d,%d,%dx%d) vs '%s' (%d,%d,%dx%d)",
                                    label,
                                    a.getMessage().getString(),
                                    a.getX(),
                                    a.getY(),
                                    a.getWidth(),
                                    a.getHeight(),
                                    b.getMessage().getString(),
                                    b.getX(),
                                    b.getY(),
                                    b.getWidth(),
                                    b.getHeight()));
                }
            }
        }
    }

    private static Button assertButtonVisibleAndInBounds(Screen screen, String needle) {
        Button found = null;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button && button.getMessage().getString().contains(needle)) {
                found = button;
                break;
            }
        }
        if (found == null) {
            throw new IllegalStateException(screen.getClass().getSimpleName() + " missing " + needle + " button");
        }
        if (!found.visible || !found.active) {
            throw new IllegalStateException(needle + " button not visible/active");
        }
        if (found.getX() < 0 || found.getY() < 0 || found.getRight() > screen.width || found.getBottom() > screen.height) {
            throw new IllegalStateException(needle + " button out of bounds");
        }
        return found;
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
        LOG.error("clientBot jukebox-hud-customizer failed at phase={}: {}", phase, msg, t);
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
            CombatClientSettings.get().resetAllHudLayouts();
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("jb stop");
                client.getConnection().sendCommand("setblock 10000 150 9997 minecraft:air");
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
