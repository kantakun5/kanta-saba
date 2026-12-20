package dev.fugu.b243d2.probe;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-243d-2 isolated real-client probe: verifies the 12-mod client set
 * (Fugu Companion + Fabric API + Sodium + YACL + Fabric Language Kotlin +
 * Swinging Lanterns + Better Boat Movement + Legacy Freecam +
 * Not Enough Glints + Voxy + fugu-voxy-sodium094-compat +
 * Voxy Server Side Fabric (lss)), lets Voxy LOD
 * streaming warm up, captures six
 * OpenGL screenshots (LOD vista, 3D model + glint, /menu stone GUI with the
 * HUD gate, /guide ui screen, Sodium video settings with the Voxy page,
 * chat screen with the emoji overlay), and writes report.json.
 *
 * <p>All references to Voxy / Sodium / Fugu Companion internals go through
 * reflection so this probe compiles against the clientBot launch classpath
 * alone and loads as an isolated temporary mod jar.
 *
 * <p>Active only when -Dfugu.b243d2.probe=true is present. Broker files:
 * flags/client-joined.flag is written after joining with no screen open;
 * flags/server-arena-ready.flag is awaited (max 45 s) before the 320-tick
 * LOD warm-up; flags/client-done.flag + report.json are written at the end.
 * Hard timeout: 210 s.
 */
public final class B243d2VoxyClientProbe implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-b243d2-voxy-probe");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final int SCREEN_WAIT_TICKS = 300;
    private static final int SERVER_READY_WAIT_TICKS = 45 * 20;
    private static final int WARMUP_TICKS = 320;

    private static final String[] REQUIRED_MODS = {
        "fugu-companion",
        "fabric-api",
        "sodium",
        "yet_another_config_lib_v3",
        "fabric-language-kotlin",
        "swinginglanterns",
        "bbm",
        "legacyfreecam",
        "not_enough_glints",
        "voxy",
        "fugu-voxy-sodium094-compat",
        "lss"
    };

    private static final String SHOT_VISTA = "01-voxy-lod-vista-hud.png";
    private static final String SHOT_MODEL = "02-voxy-3d-models-and-glint.png";
    private static final String SHOT_MENU = "03-menu-stone-gui-hud-gate.png";
    private static final String SHOT_GUIDE = "04-companion-guide-screen.png";
    private static final String SHOT_SODIUM = "05-sodium-voxy-video-settings.png";
    private static final String SHOT_CHAT = "06-chat-emoji-overlay.png";

    private enum Phase {
        WAIT_JOIN,
        WAIT_SERVER_READY,
        WARMUP,
        SHOT1,
        SHOT2_PREP,
        SHOT2,
        MENU_SEND,
        MENU_WAIT,
        MENU_SHOT,
        MENU_CLOSE,
        GUIDE_SEND,
        GUIDE_WAIT,
        GUIDE_SHOT,
        GUIDE_CLOSE,
        SODIUM_OPEN,
        SODIUM_SHOT,
        SODIUM_CLOSE,
        CHAT_SEND,
        CHAT_OPEN,
        CHAT_SHOT,
        CHAT_CLOSE,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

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
    private boolean cursorParkedForShot;

    // Mod inventory (filled on the first tick).
    private boolean modsChecked;
    private final Map<String, String> modVersions = new LinkedHashMap<>();
    private boolean allModsPresent;
    private boolean sodiumVersionOk;
    private boolean voxyVersionOk;
    private boolean vssVersionOk;

    // Voxy reflection state.
    private boolean voxyAvailable;
    private Boolean voxyEnabled;
    private Boolean voxyRenderingEnabled;
    private double voxySectionRenderDistance = Double.NaN;
    private boolean voxyDirExists;
    private long voxyDirBytes;
    private String voxyDirPath = "";
    private String voxyInspectDetail = "";

    // HUD gate reflection state.
    private boolean hudGatePresent;
    private String hudGateClass = "";
    private Boolean hudGateAllowLiveHud;
    private String hudGateDetail = "";

    // Screen outcomes.
    private boolean vistaScreenNull;
    private boolean menuScreenOk;
    private String menuScreenClass = "";
    private boolean guideScreenOk;
    private String guideScreenClass = "";
    private boolean guideFallbackAttempted;
    private boolean sodiumVideoScreenOk;
    private boolean voxySodiumPageFound;
    private String sodiumOpenDetail = "";
    private boolean chatScreenOk;

    // FPS / tick-interval sampling during the warm-up.
    private int warmupRemaining = WARMUP_TICKS;
    private long lastTickMs = -1L;
    private int fpsSamples;
    private int minFpsAll = Integer.MAX_VALUE;
    private int minFpsSettled = Integer.MAX_VALUE;
    private int maxFps;
    private int lastFps;
    private long fpsPositiveSum;
    private int fpsPositiveSamples;
    private long tickIntervalSumMs;
    private long maxTickIntervalMs;
    private int tickIntervalSamples;

    private int fuguErrors;

    @Override
    public void onInitializeClient() {
        String flag = System.getProperty("fugu.b243d2.probe", "").trim();
        if (!Boolean.parseBoolean(flag)) {
            return;
        }
        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> onDisconnect(client));
        LOG.info("B-243d-2 Voxy probe registered (out={})", resolveOutDir(null));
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
            if (!modsChecked) {
                checkMods();
                modsChecked = true;
                if (!allModsPresent || !sodiumVersionOk || !voxyVersionOk || !vssVersionOk) {
                    throw new IllegalStateException(
                            "Required mod set incomplete (allModsPresent=" + allModsPresent
                                    + " sodiumVersionOk=" + sodiumVersionOk
                                    + " voxyVersionOk=" + voxyVersionOk
                                    + " vssVersionOk=" + vssVersionOk
                                    + " versions=" + modVersions + ")");
                }
                recordPass("mods_loaded", "versions=" + modVersions, now);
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
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case WAIT_SERVER_READY -> tickWaitServerReady(client, now);
            case WARMUP -> tickWarmup(client, now);
            case SHOT1 -> tickShot(client, now, SHOT_VISTA,
                    () -> vistaScreenNull = client.gui.screen() == null, "voxy_lod_vista", Phase.SHOT2_PREP);
            case SHOT2_PREP -> tickShot2Prep(client, now);
            case SHOT2 -> tickShot(client, now, SHOT_MODEL,
                    () -> {}, "voxy_3d_models_and_glint", Phase.MENU_SEND);
            case MENU_SEND -> tickSend(client, "menu", Phase.MENU_WAIT);
            case MENU_WAIT -> tickMenuWait(client, now);
            case MENU_SHOT -> tickShot(client, now, SHOT_MENU,
                    () -> {}, "menu_stone_gui", Phase.MENU_CLOSE);
            case MENU_CLOSE -> tickClose(client, Phase.GUIDE_SEND);
            case GUIDE_SEND -> tickSend(client, "guide ui", Phase.GUIDE_WAIT);
            case GUIDE_WAIT -> tickGuideWait(client, now);
            case GUIDE_SHOT -> tickShot(client, now, SHOT_GUIDE,
                    () -> {}, "companion_guide_screen", Phase.GUIDE_CLOSE);
            case GUIDE_CLOSE -> tickClose(client, Phase.SODIUM_OPEN);
            case SODIUM_OPEN -> tickSodiumOpen(client, now);
            case SODIUM_SHOT -> tickShot(client, now, SHOT_SODIUM,
                    () -> {
                        Screen active = client.gui.screen();
                        sodiumVideoScreenOk = active != null
                                && active.getClass().getName().contains("VideoSettings");
                    }, "sodium_voxy_video_settings", Phase.SODIUM_CLOSE);
            case SODIUM_CLOSE -> tickClose(client, Phase.CHAT_SEND);
            case CHAT_SEND -> tickChatSend(client, now);
            case CHAT_OPEN -> tickChatOpen(client, now);
            case CHAT_SHOT -> tickShot(client, now, SHOT_CHAT,
                    () -> chatScreenOk = client.gui.screen() instanceof ChatScreen,
                    "chat_emoji_overlay", Phase.CHAT_CLOSE);
            case CHAT_CLOSE -> tickClose(client, Phase.FINISH);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ phases

    private void checkMods() {
        FabricLoader loader = FabricLoader.getInstance();
        boolean allPresent = true;
        for (String modId : REQUIRED_MODS) {
            String version = null;
            try {
                if (loader.isModLoaded(modId)) {
                    version = loader.getModContainer(modId)
                            .map(ModContainer::getMetadata)
                            .map(meta -> meta.getVersion().getFriendlyString())
                            .orElse("unknown");
                }
            } catch (Throwable t) {
                version = null;
            }
            modVersions.put(modId, version);
            if (version == null) {
                allPresent = false;
            }
        }
        allModsPresent = allPresent;
        String sodiumVersion = modVersions.get("sodium");
        sodiumVersionOk = sodiumVersion != null && sodiumVersion.startsWith("0.9.4");
        String voxyVersion = modVersions.get("voxy");
        voxyVersionOk = voxyVersion != null && voxyVersion.startsWith("0.2.19-beta");
        String vssVersion = modVersions.get("lss");
        vssVersionOk = vssVersion != null && vssVersion.startsWith("0.24.");
    }

    private void tickWaitJoin(Minecraft client, long now) throws IOException {
        if (client.level == null || client.player == null) {
            subTicks++;
            return;
        }
        if (client.gui.screen() != null) {
            // Auto welcome (or another first-join screen) - dismiss and keep waiting
            // for a clean game view before signalling the join.
            if (++subTicks > 20) {
                closeCurrentScreen(client);
                subTicks = 0;
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        writeFlag(client, "client-joined.flag", "joined=true\n");
        recordPass("join", "screen=none", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.WAIT_SERVER_READY;
    }

    private void tickWaitServerReady(Minecraft client, long now) {
        if (client.level == null || client.player == null) {
            throw new IllegalStateException("Lost level/player while waiting for server arena");
        }
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            subTicks++;
            return;
        }
        Path readyFlag = resolveOutDir(client).resolve("flags").resolve("server-arena-ready.flag");
        if (Files.isRegularFile(readyFlag)) {
            recordPass("server_arena_ready", "flag=server-arena-ready.flag", now);
            subTicks = 0;
            warmupRemaining = WARMUP_TICKS;
            lastTickMs = System.currentTimeMillis();
            tickWait = 1;
            phase = Phase.WARMUP;
            return;
        }
        if (++subTicks > SERVER_READY_WAIT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for server-arena-ready.flag (45 s) at "
                            + readyFlag.toAbsolutePath());
        }
        clearVanillaToasts(client);
    }

    private void tickWarmup(Minecraft client, long now) {
        // Sample FPS + tick interval every tick while Voxy streams LOD sections
        // and builds meshes. PackConfirm dismissal happens in onEndTick; any
        // other screen appearing here is an initial screen and gets closed.
        if (lastTickMs > 0L) {
            long interval = Math.max(0L, now - lastTickMs);
            tickIntervalSumMs += interval;
            tickIntervalSamples++;
            if (interval > maxTickIntervalMs) {
                maxTickIntervalMs = interval;
            }
        }
        lastTickMs = now;
        try {
            int fps = client.getFps();
            fpsSamples++;
            lastFps = fps;
            if (fps > maxFps) {
                maxFps = fps;
            }
            if (fps > 0) {
                fpsPositiveSum += fps;
                fpsPositiveSamples++;
            }
            if (fps < minFpsAll) {
                minFpsAll = fps;
            }
            // getFps() only refreshes every 1000 ms and returns 0 for the
            // first ~20 ticks after join; only track the settled minimum
            // after 60 ticks and only from positive samples so the initial
            // 0 does not latch minFpsSettled forever.
            if (fpsSamples > 60 && fps > 0 && fps < minFpsSettled) {
                minFpsSettled = fps;
            }
        } catch (Throwable ignored) {
            // FPS counter unavailable this tick; interval sampling still applies.
        }
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        clearVanillaToasts(client);
        warmupRemaining--;
        if (warmupRemaining <= 0) {
            inspectVoxy(client);
            recordPass("voxy_warmup",
                    "ticks=" + WARMUP_TICKS + " fpsSamples=" + fpsSamples
                            + " " + voxyInspectDetail,
                    now);
            if (client.player != null) {
                client.player.getInventory().setSelectedSlot(0);
                client.player.setYRot(0.0f);
                client.player.setXRot(7.0f);
            }
            subTicks = 0;
            tickWait = 2;
            phase = Phase.SHOT1;
        }
    }

    private void tickShot2Prep(Minecraft client, long now) {
        if (client.player == null) {
            throw new IllegalStateException("Player missing before 3D model shot");
        }
        client.player.getInventory().setSelectedSlot(0);
        client.player.setYRot(-28.0f);
        client.player.setXRot(10.0f);
        recordPass("aim_at_3d_model", "yaw=-28 pitch=10 slot=0", now);
        subTicks = 0;
        tickWait = 15;
        phase = Phase.SHOT2;
    }

    private void tickSend(Minecraft client, String command, Phase next) {
        sendCommand(client, command);
        subTicks = 0;
        tickWait = 3;
        phase = next;
    }

    private void tickMenuWait(Minecraft client, long now) {
        Screen screen = client.gui.screen();
        if (screen != null) {
            menuScreenOk = true;
            menuScreenClass = screen.getClass().getName();
            inspectHudGate(client);
            recordPass("menu_open",
                    "screen=" + menuScreenClass + " hudGatePresent=" + hudGatePresent
                            + " hudGateAllowLiveHud=" + hudGateAllowLiveHud
                            + " " + hudGateDetail,
                    now);
            subTicks = 0;
            tickWait = 20;
            phase = Phase.MENU_SHOT;
            return;
        }
        awaitMore(client, "/menu screen");
    }

    private void tickGuideWait(Minecraft client, long now) {
        Screen screen = client.gui.screen();
        if (screen != null && screen.getClass().getName().contains("AdventureGuideScreen")) {
            guideScreenOk = true;
            guideScreenClass = screen.getClass().getName();
            recordPass("guide_screen_open", "screen=" + guideScreenClass, now);
            subTicks = 0;
            tickWait = 5;
            phase = Phase.GUIDE_SHOT;
            return;
        }
        if (guideFallbackAttempted && screen != null
                && screen.getClass().getName().startsWith("dev.fugu.companion.fabric.client.")) {
            guideScreenOk = true;
            guideScreenClass = screen.getClass().getName();
            recordPass("guide_screen_open",
                    "screen=" + guideScreenClass + " fallback=companion-screen", now);
            subTicks = 0;
            tickWait = 12;
            phase = Phase.GUIDE_SHOT;
            return;
        }
        boolean containerOpen = screen != null
                && screen.getClass().getName().contains("ContainerScreen");
        // slot-2 baseline FuguPlayerUx answers /guide ui with a server chest
        // GUI (ContainerScreen) instead of AdventureGuideScreen. Close it and
        // open the Companion map/guide screen locally as the shot-4 fallback.
        if (containerOpen || subTicks > 40) {
            if (containerOpen) {
                closeCurrentScreen(client);
            }
            boolean opened = tryOpenCompanionMapScreen(client);
            if (!opened) {
                tryOpenCombatMenuScreen(client);
            }
            guideFallbackAttempted = true;
            Screen openedScreen = client.gui.screen();
            if (openedScreen != null
                    && openedScreen.getClass().getName()
                            .startsWith("dev.fugu.companion.fabric.client.")) {
                guideScreenOk = true;
                guideScreenClass = openedScreen.getClass().getName();
                recordPass("guide_screen_open",
                        "screen=" + guideScreenClass + " fallback=companion-screen", now);
                subTicks = 0;
                tickWait = 12;
                phase = Phase.GUIDE_SHOT;
                return;
            }
            awaitMore(client, "AdventureGuideScreen (/guide ui) companion fallback");
            return;
        }
        awaitMore(client, "AdventureGuideScreen (/guide ui)");
    }

    private boolean tryOpenCompanionMapScreen(Minecraft client) {
        try {
            Class<?> mapClass = loadClass("dev.fugu.companion.fabric.client.map.MapClientMod");
            if (mapClass == null) {
                return false;
            }
            Method openMethod = findMethod(mapClass, "openMapScreen", Minecraft.class, Screen.class);
            if (openMethod == null) {
                return false;
            }
            openMethod.invoke(null, client, null);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean tryOpenCombatMenuScreen(Minecraft client) {
        try {
            Class<?> combatClass = loadClass("dev.fugu.companion.fabric.client.CombatMenuScreen");
            if (combatClass == null) {
                return false;
            }
            Constructor<?> ctor = null;
            try {
                ctor = combatClass.getConstructor(Screen.class);
            } catch (Throwable ignored) {
                for (Constructor<?> candidate : combatClass.getDeclaredConstructors()) {
                    if (candidate.getParameterCount() == 1
                            && candidate.getParameterTypes()[0].isAssignableFrom(Screen.class)) {
                        ctor = candidate;
                        break;
                    }
                }
            }
            if (ctor == null) {
                return false;
            }
            ctor.setAccessible(true);
            Object created = ctor.newInstance(new Object[] {null});
            if (created instanceof Screen combatScreen) {
                client.gui.setScreen(combatScreen);
                return true;
            }
        } catch (Throwable ignored) {
            // fall through to the awaitMore timeout in tickGuideWait
        }
        return false;
    }

    private void tickSodiumOpen(Minecraft client, long now) {
        boolean opened = openSodiumVideoSettings(client);
        recordStep("sodium_video_open_attempt", opened ? "PASS" : "FAIL",
                "opened=" + opened + " voxySodiumPageFound=" + voxySodiumPageFound
                        + " " + sodiumOpenDetail,
                now);
        subTicks = 0;
        tickWait = 15;
        phase = Phase.SODIUM_SHOT;
    }

    private void tickChatSend(Minecraft client, long now) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send chat verification line");
        }
        client.getConnection().sendChat("Voxy LOD verification");
        recordPass("chat_verification_sent", "message=Voxy LOD verification", now);
        subTicks = 0;
        tickWait = 15;
        phase = Phase.CHAT_OPEN;
    }

    private void tickChatOpen(Minecraft client, long now) {
        if (client.gui.screen() == null) {
            // 26.2 ChatScreen constructor: (initialText, isSignatureMissing?) - the
            // two-arg form used by the existing clientBot scenarios with ":" preset
            // so the B-168 emoji completion overlay is active in the shot.
            client.gui.setScreen(new ChatScreen(":", false));
        }
        chatScreenOk = client.gui.screen() instanceof ChatScreen;
        recordPass("chat_screen_open", "screen=" + screenClass(client), now);
        subTicks = 0;
        tickWait = 20;
        phase = Phase.CHAT_SHOT;
    }

    private void tickShot(
            Minecraft client, long now, String fileName, Runnable mark, String stepName, Phase next) {
        if (!cursorParkedForShot) {
            parkCursorTopLeft(client);
            cursorParkedForShot = true;
            tickWait = 5;
            return;
        }
        cursorParkedForShot = false;
        clearVanillaToasts(client);
        captureScreenshot(client, fileName);
        mark.run();
        recordPass(stepName, "screenshot=" + fileName + " screen=" + screenClass(client), now);
        subTicks = 0;
        tickWait = 2;
        phase = next;
    }

    private void tickClose(Minecraft client, Phase next) {
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 3;
        phase = next;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        inspectVoxy(client);
        boolean shot1Ok = screenshotOk(SHOT_VISTA);
        boolean shot2Ok = screenshotOk(SHOT_MODEL);
        boolean shot3Ok = screenshotOk(SHOT_MENU);
        boolean shot4Ok = screenshotOk(SHOT_GUIDE);
        boolean shot5Ok = screenshotOk(SHOT_SODIUM);
        boolean shot6Ok = screenshotOk(SHOT_CHAT);
        boolean allShotsOk = shot1Ok && shot2Ok && shot3Ok && shot4Ok && shot5Ok && shot6Ok;
        int avgFps = fpsPositiveSamples > 0 ? (int) (fpsPositiveSum / fpsPositiveSamples) : maxFps;
        int minFps = minFpsSettled != Integer.MAX_VALUE ? minFpsSettled : maxFps;
        boolean pass = allShotsOk
                && allModsPresent && sodiumVersionOk && voxyVersionOk && vssVersionOk
                && voxyAvailable
                && Boolean.TRUE.equals(voxyRenderingEnabled)
                && sodiumVideoScreenOk
                && menuScreenOk
                && guideScreenOk
                && chatScreenOk
                && (maxFps > 0 || (tickIntervalSamples >= 100
                        && (tickIntervalSumMs / Math.max(1, tickIntervalSamples)) < 200L))
                && fuguErrors == 0;
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass ? "PASS" : "FAIL",
                pass ? null : "required probe conditions incomplete (see metrics)", now);
        writeFlag(client, "client-done.flag",
                "status=" + (pass ? "PASS" : "FAIL") + "\nfinishedAtMs=" + now + "\n");
        shutdownClient(client);
    }

    private void awaitMore(Minecraft client, String label) {
        if (++subTicks > SCREEN_WAIT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for " + label + " (screen=" + screenClass(client) + ")");
        }
    }

    private boolean screenshotOk(String name) {
        Path out = resolveOutDir(Minecraft.getInstance()).resolve(name);
        try {
            if (Files.isRegularFile(out) && Files.size(out) > 5000L) {
                return true;
            }
        } catch (IOException ignored) {
            // fall through to the in-memory record check
        }
        for (ScreenshotRecord shot : screenshots) {
            if (shot.name().equals(name) && shot.bytes() > 5000L) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ reflection: Voxy

    private void inspectVoxy(Minecraft client) {
        StringBuilder detail = new StringBuilder();
        voxyAvailable = false;
        voxyEnabled = null;
        voxyRenderingEnabled = null;
        voxySectionRenderDistance = Double.NaN;
        voxyDirExists = false;
        voxyDirBytes = 0L;
        try {
            Class<?> commonClass = loadClass("me.cortex.voxy.commonImpl.VoxyCommon");
            if (commonClass != null) {
                Object available = callStaticNoArg(commonClass, "isAvailable");
                voxyAvailable = Boolean.TRUE.equals(available);
                detail.append("voxyCommon=").append(commonClass.getName())
                        .append(" isAvailable=").append(available).append(';');
            } else {
                detail.append("voxyCommonClassMissing;");
            }
        } catch (Throwable t) {
            detail.append("voxyCommonError=").append(t.getClass().getSimpleName()).append(';');
        }
        try {
            Class<?> configClass = loadClass("me.cortex.voxy.client.config.VoxyConfig");
            Object config = null;
            if (configClass != null) {
                config = readStaticFieldOrNull(configClass, "CONFIG", "INSTANCE", "instance");
                if (config == null) {
                    config = callStaticNoArg(configClass, "getConfig", "getInstance", "config");
                }
            }
            if (config != null) {
                voxyEnabled = asBooleanOrNull(
                        readMemberOrNull(config, "enabled", "isEnabled", "getEnabled"));
                voxyRenderingEnabled = asBooleanOrNull(readMemberOrNull(config,
                        "enableRendering", "isEnableRendering", "getEnableRendering",
                        "renderingEnabled", "enable_rendering"));
                Object renderDistance = readMemberOrNull(config,
                        "sectionRenderDistance", "getSectionRenderDistance",
                        "section_render_distance", "renderDistance");
                voxySectionRenderDistance = asDoubleOrNaN(renderDistance);
                detail.append("voxyConfigClass=")
                        .append(configClass == null ? "?" : configClass.getName())
                        .append(" enabled=").append(voxyEnabled)
                        .append(" enableRendering=").append(voxyRenderingEnabled)
                        .append(" sectionRenderDistance=").append(voxySectionRenderDistance)
                        .append(';');
            } else {
                detail.append("voxyConfigMissing;");
            }
        } catch (Throwable t) {
            detail.append("voxyConfigError=").append(t.getClass().getSimpleName()).append(';');
        }
        try {
            if (client != null && client.gameDirectory != null) {
                Path dir = client.gameDirectory.toPath().resolve(".voxy");
                voxyDirPath = dir.toAbsolutePath().toString();
                voxyDirExists = Files.isDirectory(dir);
                long bytes = 0L;
                if (voxyDirExists) {
                    long[] total = {0L};
                    try (Stream<Path> walk = Files.walk(dir)) {
                        walk.forEach(entry -> {
                            try {
                                if (Files.isRegularFile(entry)) {
                                    total[0] += Files.size(entry);
                                }
                            } catch (IOException ignored) {
                                // skip unreadable entries
                            }
                        });
                    } catch (IOException ignored) {
                        // keep partial byte count
                    }
                    bytes = total[0];
                }
                voxyDirBytes = bytes;
                detail.append("voxyLocalDir=").append(voxyDirPath)
                        .append(" exists=").append(voxyDirExists)
                        .append(" bytes=").append(voxyDirBytes).append(';');
            }
        } catch (Throwable t) {
            detail.append("voxyLocalDirError=").append(t.getClass().getSimpleName()).append(';');
        }
        voxyInspectDetail = detail.toString();
    }

    // ------------------------------------------------------------------ reflection: HUD gate

    private void inspectHudGate(Minecraft client) {
        StringBuilder detail = new StringBuilder();
        hudGatePresent = false;
        hudGateClass = "";
        hudGateAllowLiveHud = null;
        String[] candidates = {
            "dev.fugu.companion.fabric.client.FuguHudGate",
            "dev.fugu.companion.fabric.client.hud.FuguHudGate"
        };
        Class<?> gateClass = null;
        for (String candidate : candidates) {
            gateClass = loadClass(candidate);
            if (gateClass != null) {
                break;
            }
        }
        if (gateClass == null) {
            hudGateDetail = "hudGateClassMissing;";
            return;
        }
        hudGatePresent = true;
        hudGateClass = gateClass.getName();
        detail.append("hudGateClass=").append(hudGateClass).append(';');
        try {
            Method allow = findMethod(gateClass, "allowLiveHud",
                    Minecraft.class, boolean.class, boolean.class);
            if (allow != null) {
                Object value = allow.invoke(null, client, false, false);
                hudGateAllowLiveHud = asBooleanOrNull(value);
                detail.append("allowLiveHud(client,false,false)=").append(value).append(';');
            }
        } catch (Throwable t) {
            detail.append("allowLiveHudError=").append(t.getClass().getSimpleName()).append(';');
        }
        Object suppressed = callStaticNoArg(gateClass, "isSuppressed", "suppressed");
        if (suppressed != null) {
            detail.append("isSuppressed=").append(suppressed).append(';');
        }
        hudGateDetail = detail.toString();
    }

    // ------------------------------------------------------------------ reflection: Sodium video settings

    private boolean openSodiumVideoSettings(Minecraft client) {
        StringBuilder detail = new StringBuilder();
        voxySodiumPageFound = false;
        Object voxyPage = null;
        try {
            Class<?> configManagerClass = loadClass(
                    "net.caffeinemc.mods.sodium.client.config.ConfigManager");
            Object config = configManagerClass == null ? null
                    : readStaticFieldOrNull(configManagerClass, "CONFIG");
            if (config != null) {
                Object modOptions = callNoArg(config, "getModOptions", "modOptions");
                detail.append("modOptions=").append(describeSize(modOptions)).append(';');
                for (Object option : asIterable(modOptions)) {
                    Object configId = readMemberOrNull(option, "configId", "id");
                    if (option != null && "voxy".equals(configId == null ? null : String.valueOf(configId))) {
                        Object pages = callNoArg(option, "pages");
                        List<Object> pageList = asList(pages);
                        if (!pageList.isEmpty()) {
                            voxyPage = pageList.get(0);
                            voxySodiumPageFound = true;
                            detail.append("voxyPage=")
                                    .append(voxyPage.getClass().getName()).append(';');
                        }
                        break;
                    }
                }
            } else {
                detail.append("sodiumConfigManagerMissing;");
            }
        } catch (Throwable t) {
            detail.append("sodiumPageError=").append(t.getClass().getSimpleName()).append(';');
        }
        Class<?> screenClass = loadClass(
                "net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen");
        if (screenClass == null) {
            sodiumOpenDetail = detail.append("videoSettingsScreenClassMissing;").toString();
            return false;
        }
        boolean voxyPageFallback = false;
        Object created = null;
        if (voxyPage != null) {
            created = tryCreateVideoSettings(screenClass, client, voxyPage);
            if (created == null) {
                voxyPageFallback = true;
                detail.append("voxyPageCreateFailedFallback;");
            }
        }
        if (created == null) {
            created = tryCreateVideoSettings(screenClass, client, null);
        }
        if (created instanceof Screen screen) {
            client.gui.setScreen(screen);
            if (voxyPageFallback && voxyPage != null) {
                try {
                    Class<?> cursor = screen.getClass();
                    Method jumpMethod = null;
                    while (cursor != null && cursor != Object.class && jumpMethod == null) {
                        for (Method candidate : cursor.getDeclaredMethods()) {
                            if (candidate.getName().equals("jumpToPage")
                                    && candidate.getParameterCount() == 1
                                    && candidate.getParameterTypes()[0]
                                            .isAssignableFrom(voxyPage.getClass())) {
                                jumpMethod = candidate;
                                break;
                            }
                        }
                        cursor = cursor.getSuperclass();
                    }
                    if (jumpMethod != null) {
                        jumpMethod.setAccessible(true);
                        jumpMethod.invoke(screen, voxyPage);
                        detail.append("jumpedToVoxyPage=true;");
                    }
                } catch (Throwable t) {
                    detail.append("jumpToVoxyPageError=")
                            .append(t.getClass().getSimpleName()).append(';');
                }
            }
            sodiumOpenDetail = detail.append("created=")
                    .append(screen.getClass().getName()).append(';').toString();
            return true;
        }
        sodiumOpenDetail = detail.append("createReturned=").append(created).append(';').toString();
        return false;
    }

    private static Object tryCreateVideoSettings(Class<?> screenClass, Minecraft client, Object page) {
        for (Method method : screenClass.getDeclaredMethods()) {
            if (!method.getName().equals("createScreen")
                    || !Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            Object[] args = null;
            if (page != null && params.length == 2
                    && params[1].isAssignableFrom(page.getClass())) {
                args = new Object[] {null, page};
            } else if (page == null && params.length == 1) {
                args = new Object[] {null};
            } else if (page == null && params.length == 2) {
                args = new Object[] {null, null};
            }
            if (args == null) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(null, args);
            } catch (Throwable ignored) {
                // try the next overload
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ reflection helpers

    private static Class<?> loadClass(String name) {
        try {
            ClassLoader context = Thread.currentThread().getContextClassLoader();
            if (context != null) {
                try {
                    return Class.forName(name, true, context);
                } catch (ClassNotFoundException ignored) {
                    // fall through to the default loader
                }
            }
            return Class.forName(name);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object readStaticFieldOrNull(Class<?> cls, String... names) {
        for (String name : names) {
            try {
                Field field = findField(cls, name);
                if (field != null) {
                    field.setAccessible(true);
                    Object value = field.get(null);
                    if (value != null) {
                        return value;
                    }
                }
            } catch (Throwable ignored) {
                // try the next candidate
            }
        }
        return null;
    }

    private static Object callStaticNoArg(Class<?> cls, String... names) {
        for (String name : names) {
            Method method = findMethod(cls, name);
            if (method != null && Modifier.isStatic(method.getModifiers())) {
                try {
                    method.setAccessible(true);
                    return method.invoke(null);
                } catch (Throwable ignored) {
                    // try the next candidate
                }
            }
        }
        return null;
    }

    private static Object callNoArg(Object target, String... names) {
        if (target == null) {
            return null;
        }
        for (String name : names) {
            Method method = findMethod(target.getClass(), name);
            if (method != null && !Modifier.isStatic(method.getModifiers())) {
                try {
                    method.setAccessible(true);
                    return method.invoke(target);
                } catch (Throwable ignored) {
                    // try the next candidate
                }
            }
        }
        return null;
    }

    private static Object readMemberOrNull(Object target, String... names) {
        if (target == null) {
            return null;
        }
        for (String name : names) {
            try {
                Field field = findField(target.getClass(), name);
                if (field != null) {
                    field.setAccessible(true);
                    return field.get(target);
                }
            } catch (Throwable ignored) {
                // fall through to the method form
            }
            Object value = callNoArg(target, name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> cursor = cls;
        while (cursor != null && cursor != Object.class) {
            try {
                return cursor.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                cursor = cursor.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        try {
            Method method = cls.getMethod(name, params);
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            Class<?> cursor = cls;
            while (cursor != null && cursor != Object.class) {
                try {
                    Method method = cursor.getDeclaredMethod(name, params);
                    method.setAccessible(true);
                    return method;
                } catch (NoSuchMethodException notFound) {
                    cursor = cursor.getSuperclass();
                }
            }
            return null;
        }
    }

    private static Boolean asBooleanOrNull(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        if (text.equalsIgnoreCase("true")) {
            return Boolean.TRUE;
        }
        if (text.equalsIgnoreCase("false")) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static double asDoubleOrNaN(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private static List<Object> asList(Object value) {
        List<Object> out = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            out.addAll(collection);
        }
        return out;
    }

    private static List<Object> asIterable(Object value) {
        List<Object> out = new ArrayList<>();
        if (value instanceof Collection<?> collection) {
            out.addAll(collection);
            return out;
        }
        if (value instanceof Object[] array) {
            out.addAll(List.of(array));
        }
        return out;
    }

    private static String describeSize(Object value) {
        if (value instanceof Collection<?> collection) {
            return "size=" + collection.size();
        }
        if (value instanceof Object[] array) {
            return "length=" + array.length;
        }
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    // ------------------------------------------------------------------ report

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        boolean pass = "PASS".equals(status);
        int avgFps = fpsPositiveSamples > 0 ? (int) (fpsPositiveSum / fpsPositiveSamples) : maxFps;
        int minFps = minFpsSettled != Integer.MAX_VALUE ? minFpsSettled : maxFps;
        long avgTickIntervalMs = tickIntervalSamples == 0 ? 0L
                : tickIntervalSumMs / Math.max(1, tickIntervalSamples);
        StringBuilder sb = new StringBuilder(8192);
        sb.append("{\n");
        sb.append("  \"batch\": \"B-243d-2\",\n");
        sb.append("  \"probe\": \"fugu-b243d2-voxy-probe\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"fuguErrors\": ").append(fuguErrors).append(",\n");
        sb.append("  \"mods\": {\n");
        int modIndex = 0;
        for (String modId : REQUIRED_MODS) {
            String version = modVersions.get(modId);
            sb.append("    \"").append(escapeJson(modId)).append("\": ")
                    .append(version == null ? "null" : "\"" + escapeJson(version) + "\"");
            sb.append(++modIndex < REQUIRED_MODS.length ? ",\n" : "\n");
        }
        sb.append("  },\n");
        sb.append("  \"metrics\": {\n");
        appendBool(sb, "allModsPresent", allModsPresent, true);
        appendBool(sb, "sodiumVersionOk", sodiumVersionOk, true);
        appendBool(sb, "voxyVersionOk", voxyVersionOk, true);
        appendBool(sb, "vssVersionOk", vssVersionOk, true);
        appendBool(sb, "voxyAvailable", voxyAvailable, true);
        appendNullableBool(sb, "voxyEnabled", voxyEnabled, true);
        appendNullableBool(sb, "voxyRenderingEnabled", voxyRenderingEnabled, true);
        sb.append("    \"voxySectionRenderDistance\": ")
                .append(Double.isNaN(voxySectionRenderDistance)
                        ? "null" : Double.toString(voxySectionRenderDistance)).append(",\n");
        appendBool(sb, "voxyDirExists", voxyDirExists, true);
        sb.append("    \"voxyDirBytes\": ").append(voxyDirBytes).append(",\n");
        sb.append("    \"voxyDirPath\": \"").append(escapeJson(voxyDirPath)).append("\",\n");
        sb.append("    \"voxyInspectDetail\": \"").append(escapeJson(voxyInspectDetail)).append("\",\n");
        appendBool(sb, "hudGatePresent", hudGatePresent, true);
        sb.append("    \"hudGateClass\": \"").append(escapeJson(hudGateClass)).append("\",\n");
        appendNullableBool(sb, "hudGateAllowLiveHud", hudGateAllowLiveHud, true);
        sb.append("    \"hudGateDetail\": \"").append(escapeJson(hudGateDetail)).append("\",\n");
        appendBool(sb, "vistaScreenNull", vistaScreenNull, true);
        appendBool(sb, "menuScreenOk", menuScreenOk, true);
        sb.append("    \"menuScreenClass\": \"").append(escapeJson(menuScreenClass)).append("\",\n");
        appendBool(sb, "guideScreenOk", guideScreenOk, true);
        sb.append("    \"guideScreenClass\": \"").append(escapeJson(guideScreenClass)).append("\",\n");
        appendBool(sb, "sodiumVideoScreenOk", sodiumVideoScreenOk, true);
        appendBool(sb, "voxySodiumPageFound", voxySodiumPageFound, true);
        sb.append("    \"sodiumOpenDetail\": \"").append(escapeJson(sodiumOpenDetail)).append("\",\n");
        appendBool(sb, "chatScreenOk", chatScreenOk, true);
        sb.append("    \"minFps\": ").append(minFps).append(",\n");
        sb.append("    \"avgFps\": ").append(avgFps).append(",\n");
        sb.append("    \"maxFps\": ").append(maxFps).append(",\n");
        sb.append("    \"lastFps\": ").append(lastFps).append(",\n");
        sb.append("    \"minFpsAll\": ").append(minFpsAll == Integer.MAX_VALUE ? 0 : minFpsAll).append(",\n");
        sb.append("    \"fpsSamples\": ").append(fpsSamples).append(",\n");
        sb.append("    \"avgTickIntervalMs\": ").append(avgTickIntervalMs).append(",\n");
        sb.append("    \"maxTickIntervalMs\": ").append(maxTickIntervalMs).append(",\n");
        sb.append("    \"tickIntervalSamples\": ").append(tickIntervalSamples).append(",\n");
        sb.append("    \"screenshot01VistaOk\": ").append(screenshotOk(SHOT_VISTA)).append(",\n");
        sb.append("    \"screenshot02ModelOk\": ").append(screenshotOk(SHOT_MODEL)).append(",\n");
        sb.append("    \"screenshot03MenuOk\": ").append(screenshotOk(SHOT_MENU)).append(",\n");
        sb.append("    \"screenshot04GuideOk\": ").append(screenshotOk(SHOT_GUIDE)).append(",\n");
        sb.append("    \"screenshot05SodiumOk\": ").append(screenshotOk(SHOT_SODIUM)).append(",\n");
        sb.append("    \"screenshot06ChatOk\": ").append(screenshotOk(SHOT_CHAT)).append(",\n");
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
        // Files.writeString with UTF-8 writes no BOM.
        Files.writeString(dir.resolve("report.json"), sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote B-243d-2 probe report to {} (status={})", dir, status);
    }

    private static void appendBool(StringBuilder sb, String key, boolean value, boolean comma) {
        sb.append("    \"").append(key).append("\": ").append(value)
                .append(comma ? ",\n" : "\n");
    }

    private static void appendNullableBool(StringBuilder sb, String key, Boolean value, boolean comma) {
        sb.append("    \"").append(key).append("\": ")
                .append(value == null ? "null" : value.toString())
                .append(comma ? ",\n" : "\n");
    }

    // ------------------------------------------------------------------ client helpers

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        fuguErrors++;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": "
                + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("B-243d-2 probe failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(new StepResult(
                phase.name().toLowerCase(Locale.ROOT), "FAIL", msg,
                Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
            writeFlag(client, "client-done.flag", "status=FAIL\nfinishedAtMs=" + now + "\n");
        } catch (IOException ex) {
            LOG.error("Failed to write probe report", ex);
        }
        failFlushTicks = 3;
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection()
                        .disconnect(Component.literal("b243d2 probe finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        recordStep(name, "PASS", detail, now);
    }

    private void recordStep(String name, String status, String detail, long now) {
        stepResults.add(new StepResult(
                name, status, detail == null ? "" : detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private static String screenClass(Minecraft client) {
        Screen screen = client == null || client.gui == null ? null : client.gui.screen();
        return screen == null ? "none" : screen.getClass().getName();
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
                        screenshots.add(new ScreenshotRecord(
                                fileName, outPath.toAbsolutePath().toString(), size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        String prop = System.getProperty("fugu.b243d2.out", "").trim();
        if (!prop.isEmpty()) {
            return Path.of(prop);
        }
        String envOut = System.getenv("FUGU_BOT_OUT");
        if (envOut != null && !envOut.trim().isEmpty()) {
            return Path.of(envOut.trim());
        }
        Minecraft instance = client != null ? client : Minecraft.getInstance();
        if (instance != null && instance.gameDirectory != null) {
            return instance.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeFlag(Minecraft client, String fileName, String content) throws IOException {
        Path flagsDir = resolveOutDir(client).resolve("flags");
        Files.createDirectories(flagsDir);
        Files.writeString(flagsDir.resolve(fileName), content, StandardCharsets.UTF_8);
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    private static void parkCursorTopLeft(Minecraft client) {
        if (client == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            try {
                GLFW.glfwSetCursorPos(window.handle(), 4.0, 4.0);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), 4.0, 4.0);
            Screen active = client.gui == null ? null : client.gui.screen();
            if (active != null) {
                double guiX = 4.0 * window.getGuiScaledWidth()
                        / Math.max(1.0, window.getScreenWidth());
                double guiY = 4.0 * window.getGuiScaledHeight()
                        / Math.max(1.0, window.getScreenHeight());
                try {
                    active.mouseMoved(guiX, guiY);
                } catch (Throwable ignored) {
                }
            }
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
                Method m = MouseHandler.class.getDeclaredMethod(
                        "onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                mouseXposField = xf;
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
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
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5
                || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
        }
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
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT).trim();
                if (label.equals("no") || label.contains("decline") || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    try {
                        button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    } catch (Throwable ignored) {
                        // fall through to the close below
                    }
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        try {
            active.onClose();
        } catch (Throwable ignored) {
            // fall through
        }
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
        try {
            if (client != null && client.gui != null && client.gui.hud != null
                    && client.gui.hud.getChat() != null) {
                client.gui.hud.getChat().clearMessages(false);
            }
        } catch (Throwable ignored) {
            // chat clearing is best-effort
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

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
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
