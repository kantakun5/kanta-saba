package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.map.FuguMapScreen;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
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
 * Automated 8-cut real-client OpenGL verification scenario for B-242c Stage 2:
 * minimap HUD (circle / player-follow) + top compass nav bar, square / north-locked / far
 * live setting reflection, FuguMapScreen Pins / Deaths / Party tabs, and the unified HUD
 * editor with MINIMAP_HUD (all 11 parts + Row 3 four-setting toolbar; toolbar placement
 * resolves clear of the minimap preview, B-242j C1) and MAP_NAV_HUD
 * (toolbar auto-moved to the bottom).
 *
 * <p>Sample pins / deaths / party / events / actors / nav state are injected locally via
 * {@link MapStateCodec} frames with a generation far above any server generation, so every
 * cut shows rich UI state even on a fresh test world with no server map data yet.
 */
public final class MapUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 8;
    private static final long SAMPLE_GEN_BASE = 9_000_000L;

    private static final UUID SAMPLE_PIN_BASE = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID SAMPLE_PIN_MINE = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID SAMPLE_PIN_HOME = UUID.fromString("00000000-0000-0000-0000-000000000103");
    private static final UUID SAMPLE_DEATH_DROPPED = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID SAMPLE_DEATH_ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000202");
    private static final UUID SAMPLE_DEATH_EMPTY = UUID.fromString("00000000-0000-0000-0000-000000000203");
    private static final UUID SAMPLE_PARTY_ID = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID SAMPLE_PARTY_MEMBER_2 = UUID.fromString("00000000-0000-0000-0000-000000000302");
    private static final UUID SAMPLE_PARTY_MEMBER_3 = UUID.fromString("00000000-0000-0000-0000-000000000303");

    private enum Phase {
        JOIN_AND_PREPARE,
        CUT01_PREPARE,
        CUT01_SHOT,
        CUT02_PREPARE,
        CUT02_SHOT,
        CUT03_OPEN_MAP,
        CUT03_WAIT_PINS,
        CUT03_SHOT,
        CUT04_WAIT_DEATHS,
        CUT04_SHOT,
        CUT05_WAIT_PARTY,
        CUT05_SHOT,
        CUT06_OPEN_EDITOR,
        CUT06_WAIT_EDITOR,
        CUT06_SHOT,
        CUT07_SELECT_MAP_NAV,
        CUT07_WAIT_EDITOR,
        CUT07_SHOT,
        CUT08_OVERFLOW_PREPARE,
        CUT08_OVERFLOW_WAIT,
        CUT08_OVERFLOW_SHOT,
        CUT08_RETURN_PREPARE,
        CUT08_RETURN_WAIT,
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
    private boolean prepSent;
    private int overlayQuietTicks = 0;
    private long sampleGen = SAMPLE_GEN_BASE;
    private int sampledPinCount;
    private int sampledDeathCount;
    private int sampledEventCount;
    private int sampledActorCount;
    private int sampledPartyMemberCount;
    private String sampledNavKind = "";
    private int mapNavToolbarTopY = -1;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public MapUiBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
            if (client.gui != null && client.gui.overlay() != null) {
                overlayQuietTicks = 0;
                return;
            }
            overlayQuietTicks = Math.min(overlayQuietTicks + 1, 10_000);
            if (overlayQuietTicks < 12) {
                return;
            }
            if (!"fugu-map-ui".equals(scenario)) {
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
            case CUT01_PREPARE -> tickCut01Prepare(client);
            case CUT01_SHOT -> tickCut01Shot(client, now);
            case CUT02_PREPARE -> tickCut02Prepare(client);
            case CUT02_SHOT -> tickCut02Shot(client, now);
            case CUT03_OPEN_MAP -> tickCut03OpenMap(client);
            case CUT03_WAIT_PINS -> tickCut03WaitPins(client);
            case CUT03_SHOT -> tickCut03Shot(client, now);
            case CUT04_WAIT_DEATHS -> tickCut04WaitDeaths(client);
            case CUT04_SHOT -> tickCut04Shot(client, now);
            case CUT05_WAIT_PARTY -> tickCut05WaitParty(client);
            case CUT05_SHOT -> tickCut05Shot(client, now);
            case CUT06_OPEN_EDITOR -> tickCut06OpenEditor(client);
            case CUT06_WAIT_EDITOR -> tickCut06WaitEditor(client);
            case CUT06_SHOT -> tickCut06Shot(client, now);
            case CUT07_SELECT_MAP_NAV -> tickCut07SelectMapNav(client);
            case CUT07_WAIT_EDITOR -> tickCut07WaitEditor(client);
            case CUT07_SHOT -> tickCut07Shot(client, now);
            case CUT08_OVERFLOW_PREPARE -> tickCut08OverflowPrepare(client);
            case CUT08_OVERFLOW_WAIT -> tickCut08OverflowWait(client);
            case CUT08_OVERFLOW_SHOT -> tickCut08OverflowShot(client, now);
            case CUT08_RETURN_PREPARE -> tickCut08ReturnPrepare(client);
            case CUT08_RETURN_WAIT -> tickCut08ReturnWait(client);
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
        if (overlayQuietTicks < 50) {
            subTicks++;
            if (subTicks > 800) {
                throw new IllegalStateException(
                        "Timed out waiting for quiet overlay (overlayQuietTicks=" + overlayQuietTicks + ")");
            }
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
                throw new IllegalStateException("Failed to switch to LIFE mode before fugu-map-ui");
            }
            return;
        }
        CombatClientSettings combatSettings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            combatSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        combatSettings.resetAllHudLayouts();
        MapClientSettings mapSettings = MapClientSettings.get();
        if (client.gameDirectory != null) {
            mapSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        mapSettings.resetToDefaults();
        mapSettings.setMinimapVisible(true);
        assertMapSettings(
                MapClientSettings.Shape.CIRCLE,
                MapClientSettings.Rotation.PLAYER_FOLLOW,
                MapClientSettings.CaveMode.AUTO,
                MapClientSettings.ZoomLevel.MEDIUM,
                true);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        client.options.keyPlayerList.setDown(false);

        if (!prepSent) {
            sendCommand(client, "time set day");
            prepSent = true;
            subTicks = 0;
            tickWait = 10;
            return;
        }

        injectSampleState(client);
        verifySampleState(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT01_PREPARE;
    }

    private void tickCut01Prepare(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        MapClientSettings settings = MapClientSettings.get();
        settings.setShape(MapClientSettings.Shape.CIRCLE);
        settings.setRotation(MapClientSettings.Rotation.PLAYER_FOLLOW);
        settings.setCaveMode(MapClientSettings.CaveMode.AUTO);
        settings.setZoomLevel(MapClientSettings.ZoomLevel.MEDIUM);
        settings.setMinimapVisible(true);
        assertMapSettings(
                MapClientSettings.Shape.CIRCLE,
                MapClientSettings.Rotation.PLAYER_FOLLOW,
                MapClientSettings.CaveMode.AUTO,
                MapClientSettings.ZoomLevel.MEDIUM,
                true);
        if (client.player != null) {
            client.player.setYRot(180.0f);
            client.player.setXRot(5.0f);
        }
        injectSampleState(client);
        verifySampleState(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT01_SHOT;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Expected no screen during minimap HUD shot, actual="
                            + client.gui.screen().getClass().getSimpleName());
        }
        MapClientState state = MapClientState.get();
        var guidance = state.computeNavigation(
                client.level.dimension().identifier().toString(),
                client.player.getX(),
                client.player.getZ(),
                client.player.getYRot());
        if (!state.navigation().isPresent() || !guidance.active() || !guidance.sameDimension()) {
            throw new IllegalStateException(
                    "Nav guidance not active/same-dimension for HUD shot (active="
                            + guidance.active()
                            + ", sameDimension="
                            + guidance.sameDimension()
                            + ")");
        }
        captureScreenshot(client, "01-minimap-and-nav-hud.png");
        recordPass(
                "01_minimap_and_nav_hud",
                "Circle minimap (PLAYER_FOLLOW/MEDIUM) + MAP_NAV compass bar, nav kind="
                        + guidance.kind()
                        + " distance="
                        + Math.round(guidance.horizontalDistance())
                        + "m pins="
                        + state.pins().size()
                        + " deaths="
                        + state.deaths().size(),
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_PREPARE;
    }

    private void tickCut02Prepare(Minecraft client) {
        MapClientSettings settings = MapClientSettings.get();
        settings.setShape(MapClientSettings.Shape.SQUARE);
        settings.setRotation(MapClientSettings.Rotation.NORTH_LOCKED);
        settings.setCaveMode(MapClientSettings.CaveMode.AUTO);
        settings.setZoomLevel(MapClientSettings.ZoomLevel.FAR);
        settings.setMinimapVisible(true);
        assertMapSettings(
                MapClientSettings.Shape.SQUARE,
                MapClientSettings.Rotation.NORTH_LOCKED,
                MapClientSettings.CaveMode.AUTO,
                MapClientSettings.ZoomLevel.FAR,
                true);
        injectSampleState(client);
        verifySampleState(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.CUT02_SHOT;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Expected no screen during square minimap shot, actual="
                            + client.gui.screen().getClass().getSimpleName());
        }
        captureScreenshot(client, "02-minimap-square-north.png");
        recordPass(
                "02_minimap_square_north",
                "Live setting reflection: SQUARE + NORTH_LOCKED + FAR (zoom radius="
                        + MapClientSettings.ZoomLevel.FAR.blockRadius()
                        + " blocks)",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT03_OPEN_MAP;
    }

    private void tickCut03OpenMap(Minecraft client) {
        closeCurrentScreen(client);
        MapClientSettings settings = MapClientSettings.get();
        settings.setShape(MapClientSettings.Shape.CIRCLE);
        settings.setRotation(MapClientSettings.Rotation.PLAYER_FOLLOW);
        settings.setZoomLevel(MapClientSettings.ZoomLevel.MEDIUM);
        settings.setMinimapVisible(true);
        injectSampleState(client);
        verifySampleState(client);
        client.gui.setScreen(new FuguMapScreen(null));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_WAIT_PINS;
    }

    private void tickCut03WaitPins(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguMapScreen mapScreen)) {
            subTicks++;
            if (subTicks == 20) {
                client.gui.setScreen(new FuguMapScreen(null));
            }
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "FuguMapScreen did not open, actual="
                                + (client.gui.screen() == null
                                        ? "null"
                                        : client.gui.screen().getClass().getSimpleName()));
            }
            return;
        }
        if (subTicks == 2 || subTicks == 5 || subTicks == 22 || subTicks == 25) {
            mapScreen.selectSideTab(FuguMapScreen.SideTab.PINS);
        }
        subTicks++;
        if (subTicks < 10) {
            return;
        }
        verifySampleState(client);
        moveCursorTo(client, mapScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_SHOT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        FuguMapScreen mapScreen = requireMapScreen(client);
        captureScreenshot(client, "03-full-map-pins-tab.png");
        recordPass(
                "03_full_map_pins_tab",
                "FuguMapScreen PINS tab with sample personal pins (pins="
                        + MapClientState.get().pins().size()
                        + ", actors="
                        + MapClientState.get().actors().size()
                        + ")",
                now);
        moveCursorTo(client, mapScreen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_WAIT_DEATHS;
    }

    private void tickCut04WaitDeaths(Minecraft client) {
        FuguMapScreen mapScreen = requireMapScreen(client);
        if (subTicks == 1 || subTicks == 3) {
            mapScreen.selectSideTab(FuguMapScreen.SideTab.DEATHS);
        }
        subTicks++;
        if (subTicks < 8) {
            return;
        }
        verifyDeathsOrdering();
        moveCursorTo(client, mapScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_SHOT;
    }

    private void tickCut04Shot(Minecraft client, long now) {
        requireMapScreen(client);
        captureScreenshot(client, "04-full-map-deaths.png");
        recordPass(
                "04_full_map_deaths",
                "FuguMapScreen DEATHS tab: active item deaths first, EMPTY_DEATH muted at bottom (deaths="
                        + MapClientState.get().deaths().size()
                        + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT05_WAIT_PARTY;
    }

    private void tickCut05WaitParty(Minecraft client) {
        FuguMapScreen mapScreen = requireMapScreen(client);
        if (subTicks == 1 || subTicks == 3) {
            mapScreen.selectSideTab(FuguMapScreen.SideTab.PARTY);
        }
        subTicks++;
        if (subTicks < 8) {
            return;
        }
        var party = MapClientState.get().party();
        if (party.isEmpty() || party.get().memberUuids().size() < 2) {
            throw new IllegalStateException(
                    "Sample party not present for PARTY tab (party="
                            + party
                            + ")");
        }
        moveCursorTo(client, mapScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_SHOT;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        requireMapScreen(client);
        captureScreenshot(client, "05-full-map-party.png");
        recordPass(
                "05_full_map_party",
                "FuguMapScreen PARTY tab with sample party (members="
                        + MapClientState.get().party().map(p -> p.memberUuids().size()).orElse(0)
                        + ")",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT06_OPEN_EDITOR;
    }

    private void tickCut06OpenEditor(Minecraft client) {
        closeCurrentScreen(client);
        MapClientSettings.get().setMinimapVisible(true);
        client.gui.setScreen(new CombatHudLayoutScreen(null, HudPart.MINIMAP_HUD));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT06_WAIT_EDITOR;
    }

    private void tickCut06WaitEditor(Minecraft client) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            subTicks++;
            if (subTicks == 25) {
                client.gui.setScreen(new CombatHudLayoutScreen(null, HudPart.MINIMAP_HUD));
            }
            if (subTicks > 100) {
                throw new IllegalStateException(
                        "CombatHudLayoutScreen did not open for MINIMAP_HUD, actual="
                                + (client.gui.screen() == null
                                        ? "null"
                                        : client.gui.screen().getClass().getSimpleName()));
            }
            return;
        }
        if (editor.partRect(HudPart.MINIMAP_HUD) == null) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("CombatHudLayoutScreen did not populate MINIMAP_HUD rect");
            }
            return;
        }
        if (editor.selectedPart() != HudPart.MINIMAP_HUD) {
            editor.selectPart(HudPart.MINIMAP_HUD);
        }
        assertAllHudPartButtonsPresent(editor, "CombatHudLayoutScreen (MINIMAP_HUD)");
        assertNoOverlappingWidgets(editor, "CombatHudLayoutScreen (MINIMAP_HUD)");
        assertMinimapRow3Visible(editor);
        // B-242j C1: placement is width-dependent — below 600px logical width the
        // centered top toolbar would hit the minimap preview, so it docks at the
        // bottom; at wider sizes (e.g. 640) it legitimately stays at the top.
        if (editor.width < 600) {
            assertToolbarAtBottom(editor, "CombatHudLayoutScreen (MINIMAP_HUD)");
            assertRow3AndActionButtonsInLowerHalf(editor, "CombatHudLayoutScreen (MINIMAP_HUD)");
        } else {
            assertToolbarAtTop(editor, "CombatHudLayoutScreen (MINIMAP_HUD)");
        }
        moveCursorTo(client, editor, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT06_SHOT;
    }

    private void tickCut06Shot(Minecraft client, long now) {
        requireScreen(client, CombatHudLayoutScreen.class);
        captureScreenshot(client, "06-hud-editor-minimap-10parts.png");
        recordPass(
                "06_hud_editor_minimap_10parts",
                "CombatHudLayoutScreen MINIMAP_HUD selected: all 11 part buttons present/unclipped,"
                        + " Row 3 four-setting toolbar (shape/rotation/cave/zoom) visible, and the toolbar"
                        + " placement resolved clear of the minimap preview for the current width (B-242j C1)",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT07_SELECT_MAP_NAV;
    }

    private void tickCut07SelectMapNav(Minecraft client) {
        CombatHudLayoutScreen editor = requireScreen(client, CombatHudLayoutScreen.class);
        editor.selectPart(HudPart.MAP_NAV_HUD);
        if (editor.selectedPart() != HudPart.MAP_NAV_HUD) {
            throw new IllegalStateException(
                    "Expected MAP_NAV_HUD selected, got " + editor.selectedPart());
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_WAIT_EDITOR;
    }

    private void tickCut07WaitEditor(Minecraft client) {
        CombatHudLayoutScreen editor = requireScreen(client, CombatHudLayoutScreen.class);
        if (editor.partRect(HudPart.MAP_NAV_HUD) == null) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("CombatHudLayoutScreen did not populate MAP_NAV_HUD rect");
            }
            return;
        }
        assertAllHudPartButtonsPresent(editor, "CombatHudLayoutScreen (MAP_NAV_HUD)");
        assertNoOverlappingWidgets(editor, "CombatHudLayoutScreen (MAP_NAV_HUD)");
        mapNavToolbarTopY = assertToolbarAtBottom(editor, "CombatHudLayoutScreen (MAP_NAV_HUD)");
        moveCursorTo(client, editor, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT07_SHOT;
    }

    private void tickCut07Shot(Minecraft client, long now) {
        CombatHudLayoutScreen editor = requireScreen(client, CombatHudLayoutScreen.class);
        captureScreenshot(client, "07-hud-editor-map-nav-bottom-toolbar.png");
        recordPass(
                "07_hud_editor_map_nav_bottom_toolbar",
                "CombatHudLayoutScreen MAP_NAV_HUD selected: toolbar auto-moved to bottom"
                        + " (toolbarTopY="
                        + mapNavToolbarTopY
                        + ", screenHeight="
                        + editor.height
                        + ") so the top compass bar preview is unobstructed",
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT08_OVERFLOW_PREPARE;
    }

    private void tickCut08OverflowPrepare(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        MapClientSettings settings = MapClientSettings.get();
        settings.setShape(MapClientSettings.Shape.CIRCLE);
        settings.setRotation(MapClientSettings.Rotation.PLAYER_FOLLOW);
        settings.setCaveMode(MapClientSettings.CaveMode.AUTO);
        settings.setZoomLevel(MapClientSettings.ZoomLevel.MEDIUM);
        settings.setMinimapVisible(true);
        assertMapSettings(
                MapClientSettings.Shape.CIRCLE,
                MapClientSettings.Rotation.PLAYER_FOLLOW,
                MapClientSettings.CaveMode.AUTO,
                MapClientSettings.ZoomLevel.MEDIUM,
                true);
        sendCommand(client, "tp " + user + " -12345678 150 -12345678 0 0");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT08_OVERFLOW_WAIT;
    }

    private void tickCut08OverflowWait(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        subTicks++;
        if (client.player != null
                && client.level != null
                && Math.abs(client.player.getX() + 12345678.5) <= 2.0
                && Math.abs(client.player.getZ() + 12345678.5) <= 2.0
                && client.gui.screen() == null) {
            subTicks = 0;
            tickWait = 10;
            phase = Phase.CUT08_OVERFLOW_SHOT;
            return;
        }
        if (subTicks > 200) {
            String actualPos =
                    client.player == null
                            ? "<no player>"
                            : String.format(
                                    Locale.ROOT,
                                    "x=%.2f y=%.2f z=%.2f",
                                    client.player.getX(),
                                    client.player.getY(),
                                    client.player.getZ());
            throw new IllegalStateException(
                    "Timed out waiting for far-coords teleport to (-12345678,150,-12345678), actual="
                            + actualPos
                            + ", screen="
                            + (client.gui.screen() == null
                                    ? "null"
                                    : client.gui.screen().getClass().getSimpleName()));
        }
    }

    private void tickCut08OverflowShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Expected no screen during far-coords minimap shot, actual="
                            + client.gui.screen().getClass().getSimpleName());
        }
        if (client.player == null) {
            throw new IllegalStateException("Expected player during far-coords minimap shot");
        }
        if (!MapClientSettings.get().minimapVisible()) {
            throw new IllegalStateException(
                    "Expected minimap visible during far-coords minimap shot, actual=false");
        }
        captureScreenshot(client, "08-minimap-coords-overflow-twoline.png");
        recordPass(
                "08_minimap_coords_overflow_twoline",
                "Far coords B-1 two-line minimap coords at tp (-12345678,150,-12345678), actual x="
                        + (int) Math.floor(client.player.getX())
                        + " y="
                        + (int) Math.floor(client.player.getY())
                        + " z="
                        + (int) Math.floor(client.player.getZ()),
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT08_RETURN_PREPARE;
    }

    private void tickCut08ReturnPrepare(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 0");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT08_RETURN_WAIT;
    }

    private void tickCut08ReturnWait(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        subTicks++;
        if (client.player != null
                && Math.abs(client.player.getX() - 10000.5) <= 3.0
                && Math.abs(client.player.getZ() - 10000.5) <= 3.0
                && client.gui.screen() == null) {
            subTicks = 0;
            tickWait = 10;
            phase = Phase.CLEANUP;
            return;
        }
        if (subTicks > 200) {
            String actualPos =
                    client.player == null
                            ? "<no player>"
                            : String.format(
                                    Locale.ROOT,
                                    "x=%.2f y=%.2f z=%.2f",
                                    client.player.getX(),
                                    client.player.getY(),
                                    client.player.getZ());
            throw new IllegalStateException(
                    "Timed out waiting for return teleport to arena (10000.5,150,10000.5), actual="
                            + actualPos
                            + ", screen="
                            + (client.gui.screen() == null
                                    ? "null"
                                    : client.gui.screen().getClass().getSimpleName()));
        }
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
        assertMapSettings(
                MapClientSettings.Shape.CIRCLE,
                MapClientSettings.Rotation.PLAYER_FOLLOW,
                MapClientSettings.CaveMode.AUTO,
                MapClientSettings.ZoomLevel.MEDIUM,
                true);
        recordPass(
                "cleanup_and_verify",
                "All "
                        + EXPECTED_SHOTS
                        + " screenshots verified (>=10KB), MapClientSettings reset to defaults, sample state cleared",
                now);
        // Stand finished only after report/done writes succeed: if a write throws, the
        // onEndTick catch must still reach failAndStop (not blocked by the finished guard)
        // so it can emit the FAIL report/done.flag and schedule shutdownClient.
        writeReport("PASS", null, now);
        writeDoneFlag(client, "PASS");
        finished = true;
        phase = Phase.DONE;
        shutdownClient(client);
    }

    // ---- sample state injection (fresh-world rich UI) ----

    private void injectSampleState(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null) {
            throw new IllegalStateException("Cannot inject sample map state without player/level");
        }
        String world = client.level.dimension().identifier().toString();
        double px = player.getX();
        double py = player.getY();
        double pz = player.getZ();
        float yaw = player.getYRot();
        UUID self = player.getUUID();
        long now = System.currentTimeMillis();
        MapClientState state = MapClientState.get();

        applySampleFrame(
                state,
                MapStateCodec.StateOp.ACTOR_DELTA,
                MapStateCodec.actorDeltaPayload(
                        List.of(
                                new MapStateCodec.ActorEntry(
                                        self,
                                        px,
                                        py,
                                        pz,
                                        yaw,
                                        player.getXRot(),
                                        MapStateCodec.ACTOR_FLAG_SELF | MapStateCodec.ACTOR_FLAG_IN_PARTY),
                                new MapStateCodec.ActorEntry(
                                        SAMPLE_PARTY_MEMBER_2,
                                        px + 10.0,
                                        py,
                                        pz + 6.0,
                                        90.0f,
                                        0.0f,
                                        MapStateCodec.ACTOR_FLAG_IN_PARTY | MapStateCodec.ACTOR_FLAG_APPROXIMATE),
                                new MapStateCodec.ActorEntry(
                                        SAMPLE_PARTY_MEMBER_3,
                                        px - 12.0,
                                        py,
                                        pz - 4.0,
                                        -90.0f,
                                        0.0f,
                                        MapStateCodec.ACTOR_FLAG_APPROXIMATE))));

        applySampleFrame(
                state,
                MapStateCodec.StateOp.PINS_PAGE,
                MapStateCodec.pinsPagePayload(
                        List.of(
                                new MapStateCodec.PinEntry(
                                        SAMPLE_PIN_BASE, world, px + 18.0, py, pz + 10.0,
                                        "拠点ピン", "crimson_red", now - 120_000L),
                                new MapStateCodec.PinEntry(
                                        SAMPLE_PIN_MINE, world, px - 24.0, py, pz - 16.0,
                                        "採掘場", "steel_blue", now - 60_000L),
                                new MapStateCodec.PinEntry(
                                        SAMPLE_PIN_HOME, world, px + 6.0, py, pz - 30.0,
                                        "帰還地点", "warm_amber", now - 10_000L))));

        applySampleFrame(
                state,
                MapStateCodec.StateOp.DEATHS_PAGE,
                MapStateCodec.deathsPagePayload(
                        List.of(
                                new MapStateCodec.DeathEntry(
                                        SAMPLE_DEATH_DROPPED, world, px + 14.0, py, pz + 22.0,
                                        MapClientState.DEATH_STATE_DROPPED_ON_GROUND, now - 60_000L, 5, 0, 0),
                                new MapStateCodec.DeathEntry(
                                        SAMPLE_DEATH_ESCROW, world, px - 18.0, py, pz + 8.0,
                                        MapClientState.DEATH_STATE_ESCROW_HELD, now - 30_000L, 3, 0, 0),
                                new MapStateCodec.DeathEntry(
                                        SAMPLE_DEATH_EMPTY, world, px + 40.0, py, pz - 40.0,
                                        MapClientState.DEATH_STATE_EMPTY_DEATH, now, 0, 0, 0))));

        applySampleFrame(
                state,
                MapStateCodec.StateOp.EVENTS_SYNC,
                MapStateCodec.eventsPayload(
                        List.of(
                                new MapStateCodec.EventEntry(
                                        "bot-map-event-raid", "RAID", "テストイベント①", world,
                                        px + 24.0, py, pz - 8.0, 12.0, now - 60_000L, now + 3_600_000L),
                                new MapStateCodec.EventEntry(
                                        "bot-map-event-raid-2", "RAID", "テストイベント②", world,
                                        px - 20.0, py, pz + 18.0, 8.0, now - 30_000L, now + 1_800_000L))));

        applySampleFrame(
                state,
                MapStateCodec.StateOp.PARTY_SYNC,
                MapStateCodec.partySyncPayload(
                        new MapStateCodec.PartyEntry(
                                SAMPLE_PARTY_ID,
                                self,
                                List.of(self, SAMPLE_PARTY_MEMBER_2, SAMPLE_PARTY_MEMBER_3),
                                now - 300_000L)));

        applySampleFrame(
                state,
                MapStateCodec.StateOp.NAV_STATE,
                MapStateCodec.navStatePayload(
                        new MapStateCodec.NavEntry("PIN", world, px + 18.0, py, pz + 10.0, true)));

        sampledPinCount = 3;
        sampledDeathCount = 3;
        sampledEventCount = 2;
        sampledActorCount = 3;
        sampledPartyMemberCount = 3;
        sampledNavKind = "PIN";
    }

    private void applySampleFrame(MapClientState state, MapStateCodec.StateOp op, byte[] payload) {
        long gen = ++sampleGen;
        boolean accepted =
                state.applyStateFrame(new MapStateCodec.Frame(op, gen, 0, 0, payload));
        if (!accepted) {
            throw new IllegalStateException(
                    "Sample " + op + " frame rejected as stale (gen=" + gen + ")");
        }
    }

    private void verifySampleState(Minecraft client) {
        MapClientState state = MapClientState.get();
        if (state.pins().size() < 3
                || state.pins().stream().noneMatch(p -> "拠点ピン".equals(p.name()))) {
            throw new IllegalStateException(
                    "Sample pins not visible in MapClientState (pins=" + state.pins().size() + ")");
        }
        verifyDeathsOrdering();
        if (state.events().size() < 2) {
            throw new IllegalStateException(
                    "Sample events not visible in MapClientState (events=" + state.events().size() + ")");
        }
        if (state.actors().size() < 3) {
            throw new IllegalStateException(
                    "Sample actors not visible in MapClientState (actors=" + state.actors().size() + ")");
        }
        var party = state.party();
        if (party.isEmpty()
                || party.get().memberUuids().size() < 2
                || !party.get().memberUuids().contains(client.player.getUUID())) {
            throw new IllegalStateException(
                    "Sample party not visible in MapClientState (party=" + party + ")");
        }
        if (state.navigation().isEmpty()
                || !"PIN".equals(state.navigation().get().kind())
                || !state.navigation().get().active()) {
            throw new IllegalStateException(
                    "Sample NAV_STATE not visible in MapClientState (navigation=" + state.navigation() + ")");
        }
        var guidance = state.computeNavigation(
                client.level.dimension().identifier().toString(),
                client.player.getX(),
                client.player.getZ(),
                client.player.getYRot());
        if (!guidance.active()
                || !guidance.sameDimension()
                || !Double.isFinite(guidance.horizontalDistance())
                || guidance.horizontalDistance() <= MapClientState.ARRIVAL_DISTANCE_BLOCKS
                || guidance.arrived()) {
            throw new IllegalStateException(
                    "Sample nav guidance invalid (active="
                            + guidance.active()
                            + ", sameDimension="
                            + guidance.sameDimension()
                            + ", distance="
                            + guidance.horizontalDistance()
                            + ", arrived="
                            + guidance.arrived()
                            + ")");
        }
        sampledPinCount = state.pins().size();
        sampledDeathCount = state.deaths().size();
        sampledEventCount = state.events().size();
        sampledActorCount = state.actors().size();
        sampledPartyMemberCount = party.get().memberUuids().size();
        sampledNavKind = guidance.kind();
    }

    private void verifyDeathsOrdering() {
        MapClientState state = MapClientState.get();
        List<MapStateCodec.DeathEntry> deaths = state.deaths();
        if (deaths.size() < 3) {
            throw new IllegalStateException(
                    "Sample deaths not visible in MapClientState (deaths=" + deaths.size() + ")");
        }
        if (!MapClientState.isActiveItemDeath(deaths.get(0))) {
            throw new IllegalStateException(
                    "Active item death must sort first, first="
                            + deaths.get(0).state()
                            + " deaths="
                            + deaths.stream().map(MapStateCodec.DeathEntry::state).toList());
        }
        if (state.firstActiveItemDeath().isEmpty()) {
            throw new IllegalStateException("firstActiveItemDeath is empty despite sample active deaths");
        }
        int emptyIndex = -1;
        for (int i = 0; i < deaths.size(); i++) {
            if (MapClientState.DEATH_STATE_EMPTY_DEATH.equals(deaths.get(i).state())) {
                emptyIndex = i;
            }
        }
        if (emptyIndex < 0 || emptyIndex != deaths.size() - 1) {
            throw new IllegalStateException(
                    "EMPTY_DEATH must be muted at the bottom (emptyIndex="
                            + emptyIndex
                            + ", deaths="
                            + deaths.stream().map(MapStateCodec.DeathEntry::state).toList()
                            + ")");
        }
    }

    private static void assertMapSettings(
            MapClientSettings.Shape shape,
            MapClientSettings.Rotation rotation,
            MapClientSettings.CaveMode caveMode,
            MapClientSettings.ZoomLevel zoomLevel,
            boolean minimapVisible) {
        MapClientSettings settings = MapClientSettings.get();
        if (settings.shape() != shape
                || settings.rotation() != rotation
                || settings.caveMode() != caveMode
                || settings.zoomLevel() != zoomLevel
                || settings.minimapVisible() != minimapVisible) {
            throw new IllegalStateException(
                    "MapClientSettings mismatch: expected shape="
                            + shape
                            + " rotation="
                            + rotation
                            + " caveMode="
                            + caveMode
                            + " zoomLevel="
                            + zoomLevel
                            + " minimapVisible="
                            + minimapVisible
                            + ", actual shape="
                            + settings.shape()
                            + " rotation="
                            + settings.rotation()
                            + " caveMode="
                            + settings.caveMode()
                            + " zoomLevel="
                            + settings.zoomLevel()
                            + " minimapVisible="
                            + settings.minimapVisible());
        }
    }

    // ---- HUD editor assertions ----

    private static List<Button> visibleButtons(Screen screen) {
        List<Button> buttons = new ArrayList<>();
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button && button.visible) {
                buttons.add(button);
            }
        }
        return buttons;
    }

    private static String normalizedLabel(Button button) {
        return button.getMessage().getString().replace("▶", "").trim();
    }

    private static boolean labelMatchesPart(String label, HudPart part) {
        return switch (part) {
            case SKILL_BAR -> label.contains("スキル");
            case HINT_PANEL -> label.contains("ガイド");
            case DUMMY_PANEL -> label.contains("DPS");
            case JUKEBOX_HUD -> label.contains("再生バー");
            case RAID_HUD -> label.contains("レイドHUD") || label.equals("レイド");
            case RAID_BANNER -> label.contains("ボス");
            case PET_HUD -> label.contains("ペット");
            case TARGET_BAR -> label.contains("HP");
            case MINIMAP_HUD -> label.contains("ミニマップ");
            case MAP_NAV_HUD -> label.contains("マップ案内") || label.contains("案内") || label.contains("ナビ");
            case LIFE_HUD -> label.contains("生活HUD") || label.contains("生活");
        };
    }

    private static void assertAllHudPartButtonsPresent(Screen screen, String label) {
        List<Button> buttons = visibleButtons(screen);
        List<String> missing = new ArrayList<>();
        for (HudPart part : HudPart.values()) {
            boolean found = buttons.stream().anyMatch(b -> labelMatchesPart(normalizedLabel(b), part));
            if (!found) {
                missing.add(part.name());
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    label
                            + " is missing HUD part buttons "
                            + missing
                            + " (visible buttons="
                            + buttons.stream().map(b -> normalizedLabel(b)).toList()
                            + ")");
        }
    }

    private static void assertMinimapRow3Visible(Screen screen) {
        List<Button> buttons = visibleButtons(screen);
        List<String> labels = buttons.stream().map(MapUiBotScenario::normalizedLabel).toList();
        boolean shape = labels.stream().anyMatch(l -> l.contains("形状") || l.contains("四角") || l.contains("丸"));
        boolean rotation =
                labels.stream().anyMatch(l -> l.contains("回転") || l.contains("追従") || l.contains("北固定"));
        boolean cave = labels.stream().anyMatch(l -> l.contains("洞窟") || l.contains("地上") || l.contains("自動"));
        boolean zoom = labels.stream().anyMatch(
                l -> l.contains("ズーム") || l.contains("近") || l.contains("遠") || l.equals("中"));
        if (!shape || !rotation || !cave || !zoom) {
            throw new IllegalStateException(
                    "MINIMAP_HUD Row 3 four-setting toolbar not fully visible (shape="
                            + shape
                            + ", rotation="
                            + rotation
                            + ", cave="
                            + cave
                            + ", zoom="
                            + zoom
                            + ", visible buttons="
                            + labels
                            + ")");
        }
    }

    private static int partButtonsTopY(Screen screen, String label) {
        List<Button> partButtons = visibleButtons(screen).stream()
                .filter(b -> {
                    String text = normalizedLabel(b);
                    for (HudPart part : HudPart.values()) {
                        if (labelMatchesPart(text, part)) {
                            return true;
                        }
                    }
                    return false;
                })
                .toList();
        if (partButtons.isEmpty()) {
            throw new IllegalStateException(label + " has no visible HUD part buttons");
        }
        return partButtons.stream().mapToInt(AbstractWidget::getY).min().orElseThrow();
    }

    private static int assertToolbarAtBottom(Screen screen, String label) {
        int topY = partButtonsTopY(screen, label);
        if (topY <= screen.height / 2) {
            throw new IllegalStateException(
                    label
                            + " toolbar did not auto-move to the bottom (partButtonsTopY="
                            + topY
                            + ", height="
                            + screen.height
                            + ")");
        }
        return topY;
    }

    private static int assertToolbarAtTop(Screen screen, String label) {
        int topY = partButtonsTopY(screen, label);
        if (topY > screen.height / 2) {
            throw new IllegalStateException(
                    label
                            + " toolbar did not stay at the top (partButtonsTopY="
                            + topY
                            + ", height="
                            + screen.height
                            + ")");
        }
        return topY;
    }

    /** B-242j C1: Row 3 minimap settings and the action row sit in the lower half. */
    private static void assertRow3AndActionButtonsInLowerHalf(Screen screen, String label) {
        List<Button> buttons = visibleButtons(screen);
        List<Button> row3Buttons =
                buttons.stream()
                        .filter(
                                b -> {
                                    String text = normalizedLabel(b);
                                    return text.contains("形状")
                                            || text.contains("回転")
                                            || text.contains("洞窟")
                                            || text.contains("ズーム");
                                })
                        .toList();
        List<String> row3Labels = row3Buttons.stream().map(MapUiBotScenario::normalizedLabel).toList();
        boolean hasShape = row3Labels.stream().anyMatch(l -> l.contains("形状"));
        boolean hasRotation = row3Labels.stream().anyMatch(l -> l.contains("回転"));
        boolean hasCave = row3Labels.stream().anyMatch(l -> l.contains("洞窟"));
        boolean hasZoom = row3Labels.stream().anyMatch(l -> l.contains("ズーム"));
        List<Button> actionButtons =
                buttons.stream()
                        .filter(
                                b -> {
                                    String text = normalizedLabel(b);
                                    return text.contains("全リセット") || text.equals("保存");
                                })
                        .toList();
        if (!hasShape || !hasRotation || !hasCave || !hasZoom || actionButtons.size() < 2) {
            throw new IllegalStateException(
                    label
                            + " Row 3/action buttons not fully visible (row3="
                            + row3Labels
                            + ", action="
                            + actionButtons.stream().map(MapUiBotScenario::normalizedLabel).toList()
                            + ")");
        }
        int half = screen.height / 2;
        List<Button> checked = new ArrayList<>(row3Buttons);
        checked.addAll(actionButtons);
        for (Button button : checked) {
            if (button.getY() < half) {
                throw new IllegalStateException(
                        label
                                + " button '"
                                + normalizedLabel(button)
                                + "' is not in the lower half (y="
                                + button.getY()
                                + ", height="
                                + screen.height
                                + ")");
            }
        }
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

    private static FuguMapScreen requireMapScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguMapScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguMapScreen, actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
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
        LOG.error("clientBot fugu-map-ui failed at phase={}: {}", phase, msg, t);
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
            MapClientSettings.get().resetToDefaults();
            MapClientSettings.get().setMinimapVisible(true);
            CombatClientSettings.get().resetAllHudLayouts();
            MapClientState.get().reset();
            client.options.setCameraType(CameraType.FIRST_PERSON);
            client.options.keyPlayerList.setDown(false);
            closeCurrentScreen(client);
        } catch (Throwable ignored) {
        }
        // Never leave the bot saved at far coords (Cut 08): best-effort return to the arena.
        try {
            if (client.getConnection() != null) {
                sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 0");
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
        sb.append("    \"pinCount\": ").append(sampledPinCount).append(",\n");
        sb.append("    \"deathCount\": ").append(sampledDeathCount).append(",\n");
        sb.append("    \"eventCount\": ").append(sampledEventCount).append(",\n");
        sb.append("    \"actorCount\": ").append(sampledActorCount).append(",\n");
        sb.append("    \"partyMemberCount\": ").append(sampledPartyMemberCount).append(",\n");
        sb.append("    \"navKind\": \"").append(escapeJson(sampledNavKind)).append("\"\n");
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
        String body = sb.toString();
        Files.writeString(dir.resolve("report.json"), body, StandardCharsets.UTF_8);
        Files.writeString(dir.resolve("result.json"), body, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report/result to {} (status={})", dir.resolve("report.json"), status);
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
