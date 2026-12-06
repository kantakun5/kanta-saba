package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.koma.KomaClientState;
import dev.fugu.companion.client.koma.KomaLayoutMath.Rect;
import dev.fugu.companion.client.koma.KomaSnapshot;
import dev.fugu.companion.fabric.client.koma.FuguKomaBattleScreen;
import dev.fugu.companion.fabric.client.mixin.ChatMessagesAccessor;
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
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client OpenGL scenario for B-176 Koma Battle Companion UI. */
public final class KomaBattleUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;

    private enum Phase {
        JOIN_AND_PREPARE,
        ARENA_SETTLE,
        SOLO_OPEN_WAIT,
        SOLO_HOVER_WAIT,
        SOLO_SHOT,
        SOLO_COMPLETE_WAIT,
        MULTI_OPEN_WAIT,
        MULTI_CONTEND_WAIT,
        MULTI_HOVER_WAIT,
        MULTI_SHOT,
        BATTLE_WAIT,
        BATTLE_CLASH_WAIT,
        BATTLE_CLASH_SHOT,
        BATTLE_VICTORY_WAIT,
        BATTLE_VICTORY_SHOT,
        RESULT_WAIT,
        RESULT_SHOT,
        CLOSE_HUNT_WAIT,
        CLASSIC_DEMO_WAIT,
        CLASSIC_CHEST_WAIT,
        CLASSIC_SHOT,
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
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean classicCmdSent;
    private int failFlushTicks = -1;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public KomaBattleUiBotScenario(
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
            if (!"koma-battle-ui".equals(scenario)) {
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
            case ARENA_SETTLE -> tickArenaSettle(client);
            case SOLO_OPEN_WAIT -> tickSoloOpenWait(client);
            case SOLO_HOVER_WAIT -> { tickWait = 1; phase = Phase.SOLO_SHOT; }
            case SOLO_SHOT -> tickSoloShot(client, now);
            case SOLO_COMPLETE_WAIT -> tickSoloCompleteWait(client);
            case MULTI_OPEN_WAIT -> tickMultiOpenWait(client);
            case MULTI_CONTEND_WAIT -> tickMultiContendWait(client);
            case MULTI_HOVER_WAIT -> { tickWait = 1; phase = Phase.MULTI_SHOT; }
            case MULTI_SHOT -> tickMultiShot(client, now);
            case BATTLE_WAIT -> tickBattleWait(client);
            case BATTLE_CLASH_WAIT -> tickBattleClashWait(client);
            case BATTLE_CLASH_SHOT -> tickBattleClashShot(client, now);
            case BATTLE_VICTORY_WAIT -> tickBattleVictoryWait(client);
            case BATTLE_VICTORY_SHOT -> tickBattleVictoryShot(client, now);
            case RESULT_WAIT -> tickResultWait(client);
            case RESULT_SHOT -> tickResultShot(client, now);
            case CLOSE_HUNT_WAIT -> tickCloseHuntWait(client);
            case CLASSIC_DEMO_WAIT -> tickClassicDemoWait(client);
            case CLASSIC_CHEST_WAIT -> tickClassicChestWait(client);
            case CLASSIC_SHOT -> tickClassicShot(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        if (!arenaConfirmed) {
            boolean nearArena =
                    Math.abs(player.getX() - ARENA_X) < 15.0
                            && Math.abs(player.getZ() - ARENA_Z) < 15.0;
            if (!nearArena && subTicks < 60) {
                subTicks++;
                return;
            }
            arenaConfirmed = true;
            subTicks = 0;
            tickWait = 6;
            phase = Phase.ARENA_SETTLE;
        }
    }

    private void tickArenaSettle(Minecraft client) {
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to enter LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "loot demo pack fast " + user);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SOLO_OPEN_WAIT;
    }

    private void tickSoloOpenWait(Minecraft client) {
        FuguKomaBattleScreen screen = openKomaScreenOrWait(client, 80, "solo draft");
        if (screen == null) {
            return;
        }
        KomaSnapshot snap = screen.currentSnapshot();
        if (!"SELECTING".equalsIgnoreCase(snap.phase()) || screen.entryCardCount() <= 0) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Solo draft did not enter SELECTING");
            }
            return;
        }
        hoverCard(client, screen, 0);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.SOLO_HOVER_WAIT;
    }

    private void tickSoloShot(Minecraft client, long now) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        hoverCard(client, screen, 0);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-koma-companion-solo-draft.png");
        recordPass("solo_draft_shot", "entries=" + screen.entryCardCount(), now);
        screen.clickEntryByIndex(0);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SOLO_COMPLETE_WAIT;
    }

    private void tickSoloCompleteWait(Minecraft client) {
        boolean doneChat = hasChatLineContaining(client, "コマバトル完了");
        if (!doneChat || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > 220) {
                throw new IllegalStateException(
                        "Solo draft did not complete (chat=" + doneChat + ", screen=" + client.gui.screen() + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "loot demo hunt fast " + user + " rival");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MULTI_OPEN_WAIT;
    }

    private void tickMultiOpenWait(Minecraft client) {
        FuguKomaBattleScreen screen = openKomaScreenOrWait(client, 80, "multi hunt");
        if (screen == null) {
            return;
        }
        KomaSnapshot snap = screen.currentSnapshot();
        if (!"SELECTING".equalsIgnoreCase(snap.phase()) || screen.entryCardCount() <= 0) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Multi hunt did not enter SELECTING");
            }
            return;
        }
        screen.clickEntryByIndex(0);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.MULTI_CONTEND_WAIT;
    }

    private void tickMultiContendWait(Minecraft client) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MULTI_HOVER_WAIT;
    }

    private void tickMultiShot(Minecraft client, long now) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        clearVanillaToasts(client);
        captureScreenshot(client, "02-koma-companion-multi-contend.png");
        KomaSnapshot snap = screen.currentSnapshot();
        recordPass("multi_contend_shot", "participants=" + snap.participants().size(), now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.BATTLE_WAIT;
    }

    private void tickBattleWait(Minecraft client) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        KomaSnapshot snap = screen.currentSnapshot();
        if (!"ANIMATING_BATTLE".equalsIgnoreCase(snap.phase())) {
            subTicks++;
            if (subTicks > 240) {
                throw new IllegalStateException("Did not enter ANIMATING_BATTLE, phase=" + snap.phase());
            }
            return;
        }
        moveMouseToGuiPos(client, screen, 4.0, 4.0);
        subTicks = 0;
        phase = Phase.BATTLE_CLASH_WAIT;
    }

    private void tickBattleClashWait(Minecraft client) {
        requireKomaScreen(client);
        float elapsed = KomaClientState.get().currentBattleElapsedSec();
        String p = KomaClientState.get().snapshot().phase();
        if (elapsed >= 1.48f || "RESULT".equalsIgnoreCase(p)) {
            subTicks = 0;
            phase = Phase.BATTLE_CLASH_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 160) {
            throw new IllegalStateException("Battle clash timing exceeded, elapsed=" + elapsed);
        }
    }

    private void tickBattleClashShot(Minecraft client, long now) {
        requireKomaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "03-koma-companion-spin-clash.png");
        recordPass("battle_spin_clash_shot", "elapsed=" + KomaClientState.get().currentBattleElapsedSec(), now);
        subTicks = 0;
        phase = Phase.BATTLE_VICTORY_WAIT;
    }

    private void tickBattleVictoryWait(Minecraft client) {
        requireKomaScreen(client);
        float elapsed = KomaClientState.get().currentBattleElapsedSec();
        String p = KomaClientState.get().snapshot().phase();
        if (elapsed >= 3.55f || "RESULT".equalsIgnoreCase(p)) {
            subTicks = 0;
            phase = Phase.BATTLE_VICTORY_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 160) {
            throw new IllegalStateException("Battle victory timing exceeded, elapsed=" + elapsed);
        }
    }

    private void tickBattleVictoryShot(Minecraft client, long now) {
        requireKomaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "04-koma-companion-victory-confetti.png");
        recordPass("battle_victory_confetti_shot", "elapsed=" + KomaClientState.get().currentBattleElapsedSec(), now);
        subTicks = 0;
        phase = Phase.RESULT_WAIT;
    }

    private void tickResultWait(Minecraft client) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        KomaSnapshot snap = screen.currentSnapshot();
        if ("RESULT".equalsIgnoreCase(snap.phase()) && snap.hasResult()) {
            subTicks = 0;
            tickWait = 2;
            phase = Phase.RESULT_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 140) {
            throw new IllegalStateException("Did not enter RESULT within 6s, phase=" + snap.phase());
        }
    }

    private void tickResultShot(Minecraft client, long now) {
        FuguKomaBattleScreen screen = requireKomaScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "05-koma-companion-result-board.png");
        recordPass("result_board_shot", "outcomes=" + screen.currentSnapshot().result().outcomes().size(), now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.CLOSE_HUNT_WAIT;
    }

    private void tickCloseHuntWait(Minecraft client) {
        if (KomaClientState.get().snapshot().open() && subTicks < 60) {
            subTicks++;
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "loot demo pack fast " + user);
        classicCmdSent = false;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CLASSIC_DEMO_WAIT;
    }

    private void tickClassicDemoWait(Minecraft client) {
        FuguKomaBattleScreen screen = openKomaScreenOrWait(client, 80, "classic fallback demo");
        if (screen == null) {
            return;
        }
        if (!classicCmdSent) {
            sendCommand(client, "loot classic");
            classicCmdSent = true;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CLASSIC_CHEST_WAIT;
        }
    }

    private void tickClassicChestWait(Minecraft client) {
        Screen active = client.gui.screen();
        if (active instanceof AbstractContainerScreen<?> chest && chest.getMenu().slots.size() >= 54) {
            subTicks = 0;
            tickWait = 3;
            phase = Phase.CLASSIC_SHOT;
            return;
        }
        subTicks++;
        if (subTicks > 80) {
            throw new IllegalStateException("Vanilla 54-slot chest GUI did not open on /loot classic");
        }
    }

    private void tickClassicShot(Minecraft client, long now) {
        clearVanillaToasts(client);
        captureScreenshot(client, "06-koma-classic-fallback-chest.png");
        recordPass("classic_fallback_chest_shot", "54-slot chest verified", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "clear " + user);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "screenshots=" + screenshots.size(), now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private FuguKomaBattleScreen openKomaScreenOrWait(Minecraft client, int maxTicks, String label) {
        if (client.gui.screen() instanceof FuguKomaBattleScreen screen && KomaClientState.get().snapshot().open()) {
            return screen;
        }
        subTicks++;
        if (subTicks > maxTicks) {
            throw new IllegalStateException("FuguKomaBattleScreen did not open for " + label);
        }
        return null;
    }

    private FuguKomaBattleScreen requireKomaScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguKomaBattleScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguKomaBattleScreen at phase=" + phase + ", actual=" + client.gui.screen());
    }

    private static void hoverCard(Minecraft client, FuguKomaBattleScreen screen, int index) {
        Rect r = screen.entryCardRect(index);
        if (r != null) {
            moveMouseToGuiPos(client, screen, r.x() + r.width() * 0.5, r.y() + r.height() * 0.5);
        }
    }

    private static void moveMouseToGuiPos(Minecraft client, Screen screen, double guiX, double guiY) {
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

    private static boolean hasChatLineContaining(Minecraft client, String needle) {
        if (client == null || client.gui == null || client.gui.hud == null) {
            return false;
        }
        ChatComponent chat = client.gui.hud.getChat();
        if (!(chat instanceof ChatMessagesAccessor accessor)) {
            return false;
        }
        for (GuiMessage msg : accessor.fugu$allMessages()) {
            if (msg != null && msg.content() != null && msg.content().getString().contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) return;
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) return;
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot koma-battle-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) return;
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
        if (outDirRaw != null && !outDirRaw.isBlank()) return Path.of(outDirRaw);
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
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) sb.append(',');
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) return false;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ") || label.contains("拒否") || label.contains("no")
                        || label.contains("decline") || label.contains("キャンセル") || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) client.gui.setScreen(null);
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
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
