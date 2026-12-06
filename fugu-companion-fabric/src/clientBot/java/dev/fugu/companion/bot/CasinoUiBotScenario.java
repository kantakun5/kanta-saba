package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.casino.CasinoClientState;
import dev.fugu.companion.client.casino.CasinoSnapshot;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.fabric.client.casino.CasinoNetworking;
import dev.fugu.companion.fabric.client.casino.FuguCasinoScreen;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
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
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated real-client OpenGL scenario for B-170 Fugu Casino Reborn UI. */
public final class CasinoUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    private enum Phase {
        JOIN_AND_PREPARE,
        MENU_OPEN_WAIT,
        MENU_SHOT,
        LOBBY_WAIT,
        LOBBY_SHOT,
        CRASH_WAIT,
        CRASH_LAUNCH_WAIT,
        CRASH_SHOT,
        CRASH_SETTLE_WAIT,
        ROULETTE_WAIT,
        ROULETTE_SPIN_SHOT,
        ROULETTE_SETTLE_WAIT,
        BJ_WAIT,
        BJ_DEAL_WAIT,
        BJ_SHOT,
        BJ_STAND_WAIT,
        SLOT_WAIT,
        SLOT_SPIN_SHOT,
        SLOT_SETTLE_WAIT,
        COINFLIP_WAIT,
        COINFLIP_SHOT,
        JUICE_DEMO_SHOT,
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
    private int failFlushTicks = -1;

    private int gamesVisited;
    private long maxSeqObserved;

    public CasinoUiBotScenario(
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
            if (!"casino-reborn".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            CasinoSnapshot curSnap = CasinoClientState.get().snapshot();
            if (curSnap != null && curSnap.seq() > maxSeqObserved) {
                maxSeqObserved = curSnap.seq();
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
            case MENU_OPEN_WAIT -> tickMenuOpenWait(client);
            case MENU_SHOT -> tickMenuShot(client, now);
            case LOBBY_WAIT -> tickLobbyWait(client);
            case LOBBY_SHOT -> tickLobbyShot(client, now);
            case CRASH_WAIT -> tickCrashWait(client);
            case CRASH_LAUNCH_WAIT -> tickCrashLaunchWait(client);
            case CRASH_SHOT -> tickCrashShot(client, now);
            case CRASH_SETTLE_WAIT -> tickCrashSettleWait(client);
            case ROULETTE_WAIT -> tickRouletteWait(client);
            case ROULETTE_SPIN_SHOT -> tickRouletteSpinShot(client, now);
            case ROULETTE_SETTLE_WAIT -> tickRouletteSettleWait(client);
            case BJ_WAIT -> tickBjWait(client);
            case BJ_DEAL_WAIT -> tickBjDealWait(client);
            case BJ_SHOT -> tickBjShot(client, now);
            case BJ_STAND_WAIT -> tickBjStandWait(client);
            case SLOT_WAIT -> tickSlotWait(client);
            case SLOT_SPIN_SHOT -> tickSlotSpinShot(client, now);
            case SLOT_SETTLE_WAIT -> tickSlotSettleWait(client);
            case COINFLIP_WAIT -> tickCoinflipWait(client);
            case COINFLIP_SHOT -> tickCoinflipShot(client, now);
            case JUICE_DEMO_SHOT -> tickJuiceDemoShot(client, now);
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
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 35) {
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
                throw new IllegalStateException("Failed to ensure LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        sendCommand(client, "fugujobs grant " + user + " 5000");
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "menu");
        subTicks = 0;
        tickWait = 12;
        phase = Phase.MENU_OPEN_WAIT;
    }

    private void tickMenuOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "menu");
            }
            if (subTicks > 65) {
                throw new IllegalStateException("/menu did not open");
            }
            return;
        }
        Slot casinoSlot = slotAtIndex(chest, 52);
        if (casinoSlot == null || !casinoSlot.hasItem() || !casinoSlot.getItem().is(Items.FIREWORK_ROCKET)) {
            throw new IllegalStateException("Expected FIREWORK_ROCKET カジノラウンジ at /menu slot 52");
        }
        hoverSlot(client, chest, casinoSlot);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MENU_SHOT;
    }

    private void tickMenuShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            throw new IllegalStateException("/menu closed before screenshot");
        }
        Slot casinoSlot = slotAtIndex(chest, 52);
        if (casinoSlot != null) {
            hoverSlot(client, chest, casinoSlot);
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "01-menu-casino-slot52.png");
        recordPass("menu_casino_slot52", "slot52=FIREWORK_ROCKET カジノラウンジ", now);
        clickSlot(client, chest, 52);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LOBBY_WAIT;
    }

    private void tickLobbyWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguCasinoScreen)) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "casino");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FuguCasinoScreen did not open from /menu slot 52");
            }
            return;
        }
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!snap.open() || snap.seq() <= 0L) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("CasinoSnapshot not received");
            }
            return;
        }
        gamesVisited++;
        subTicks = 0;
        tickWait = 4;
        phase = Phase.LOBBY_SHOT;
    }

    private void tickLobbyShot(Minecraft client, long now) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "02-casino-lobby.png");
        recordPass(
                "casino_lobby",
                "seq=" + snap.seq() + " balance=" + snap.balanceMinor() + " jp=" + snap.jackpotPoolMinor(),
                now);
        screen.openGameForTest("CRASH");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CRASH_WAIT;
    }

    private void tickCrashWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!"CRASH".equalsIgnoreCase(snap.activeGame())) {
            subTicks++;
            if (subTicks == 15) {
                CasinoNetworking.openGame("CRASH");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("CRASH view did not load");
            }
            return;
        }
        gamesVisited++;
        CasinoNetworking.crashStart(10_000L, 0);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CRASH_LAUNCH_WAIT;
    }

    private void tickCrashLaunchWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        String cp = snap.crash() == null ? "IDLE" : snap.crash().phase();
        if ("IDLE".equals(cp)) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Crash round did not start");
            }
            return;
        }
        // Wait 4 ticks so curve grows visibly (or settles if instant bust)
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CRASH_SHOT;
    }

    private void tickCrashShot(Minecraft client, long now) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "03-casino-crash-stage.png");
        recordPass(
                "casino_crash",
                "phase=" + snap.crash().phase() + " multBps=" + snap.crash().currentMultBps(),
                now);
        if ("FLYING".equals(snap.crash().phase())) {
            CasinoNetworking.crashCashout();
        }
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CRASH_SETTLE_WAIT;
    }

    private void tickCrashSettleWait(Minecraft client) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if ("FLYING".equals(snap.crash().phase())) {
            CasinoNetworking.crashCashout();
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Crash cashout did not settle");
            }
            return;
        }
        screen.openGameForTest("ROULETTE");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ROULETTE_WAIT;
    }

    private void tickRouletteWait(Minecraft client) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!"ROULETTE".equalsIgnoreCase(snap.activeGame())) {
            subTicks++;
            if (subTicks == 15) {
                CasinoNetworking.openGame("ROULETTE");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("ROULETTE view did not load");
            }
            return;
        }
        gamesVisited++;
        screen.setRouletteBetForTest("RED", 7);
        CasinoNetworking.rouletteSpin("RED", 10_000L, 0);
        subTicks = 0;
        tickWait = 12;
        phase = Phase.ROULETTE_SPIN_SHOT;
    }

    private void tickRouletteSpinShot(Minecraft client, long now) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "04-casino-roulette-stage.png");
        recordPass(
                "casino_roulette",
                "phase=" + snap.roulette().phase() + " winNum=" + snap.roulette().winningNumber(),
                now);
        subTicks = 0;
        tickWait = 36;
        phase = Phase.ROULETTE_SETTLE_WAIT;
    }

    private void tickRouletteSettleWait(Minecraft client) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if ("SPINNING".equals(snap.roulette().phase()) && subTicks < 40) {
            subTicks++;
            return;
        }
        screen.openGameForTest("BLACKJACK");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.BJ_WAIT;
    }

    private void tickBjWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!"BLACKJACK".equalsIgnoreCase(snap.activeGame())) {
            subTicks++;
            if (subTicks == 15) {
                CasinoNetworking.openGame("BLACKJACK");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("BLACKJACK view did not load");
            }
            return;
        }
        gamesVisited++;
        CasinoNetworking.bjDeal(10_000L);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.BJ_DEAL_WAIT;
    }

    private void tickBjDealWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (snap.blackjack().playerCards().isEmpty()) {
            subTicks++;
            if (subTicks > 45) {
                throw new IllegalStateException("Blackjack deal did not produce cards");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.BJ_SHOT;
    }

    private void tickBjShot(Minecraft client, long now) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "05-casino-blackjack-table.png");
        recordPass(
                "casino_blackjack",
                "phase=" + snap.blackjack().phase() + " pCards=" + snap.blackjack().playerCards().size(),
                now);
        if ("INSURANCE".equals(snap.blackjack().phase())) {
            CasinoNetworking.bjAction("BJ_NO_INSURANCE");
        } else if ("PLAYING".equals(snap.blackjack().phase())) {
            CasinoNetworking.bjAction("BJ_STAND");
        }
        subTicks = 0;
        tickWait = 8;
        phase = Phase.BJ_STAND_WAIT;
    }

    private void tickBjStandWait(Minecraft client) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if ("INSURANCE".equals(snap.blackjack().phase())) {
            CasinoNetworking.bjAction("BJ_NO_INSURANCE");
            tickWait = 6;
            return;
        }
        if ("PLAYING".equals(snap.blackjack().phase())) {
            CasinoNetworking.bjAction("BJ_STAND");
            subTicks++;
            if (subTicks < 30) {
                tickWait = 4;
                return;
            }
        }
        screen.openGameForTest("SLOT");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.SLOT_WAIT;
    }

    private void tickSlotWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!"SLOT".equalsIgnoreCase(snap.activeGame())) {
            subTicks++;
            if (subTicks == 15) {
                CasinoNetworking.openGame("SLOT");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SLOT view did not load");
            }
            return;
        }
        gamesVisited++;
        CasinoNetworking.slotSpin(10_000L);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.SLOT_SPIN_SHOT;
    }

    private void tickSlotSpinShot(Minecraft client, long now) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "06-casino-slot-machine.png");
        recordPass(
                "casino_slot",
                "phase=" + snap.slot().phase() + " peka=" + snap.slot().peka(),
                now);
        subTicks = 0;
        tickWait = 45;
        phase = Phase.SLOT_SETTLE_WAIT;
    }

    private void tickSlotSettleWait(Minecraft client) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if ("SPINNING".equals(snap.slot().phase()) && subTicks < 45) {
            subTicks++;
            return;
        }
        screen.openGameForTest("COINFLIP");
        subTicks = 0;
        tickWait = 4;
        phase = Phase.COINFLIP_WAIT;
    }

    private void tickCoinflipWait(Minecraft client) {
        requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        if (!"COINFLIP".equalsIgnoreCase(snap.activeGame())) {
            subTicks++;
            if (subTicks == 15) {
                CasinoNetworking.openGame("COINFLIP");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("COINFLIP view did not load");
            }
            return;
        }
        gamesVisited++;
        CasinoNetworking.coinflipSolo(10_000L, 0);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.COINFLIP_SHOT;
    }

    private void tickCoinflipShot(Minecraft client, long now) {
        FuguCasinoScreen screen = requireCasinoScreen(client);
        CasinoSnapshot snap = CasinoClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "07-casino-coinflip.png");
        recordPass(
                "casino_coinflip",
                "phase=" + snap.coinflip().phase() + " res=" + snap.coinflip().resultSide(),
                now);
        // Showcase the full dopamine JACKPOT particle burst + banner overlay for visual QA
        screen.triggerDemoJuiceForTest(
                "JACKPOT", "★ JACKPOT!! ★", "トーテム×3 揃い!! 50x 配当", 500_000L, 125_000L);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.JUICE_DEMO_SHOT;
    }

    private void tickJuiceDemoShot(Minecraft client, long now) {
        requireCasinoScreen(client);
        clearVanillaToasts(client);
        captureScreenshot(client, "08-casino-jackpot-celebration.png");
        recordPass("casino_jackpot_celebration", "particles+banner+rollup captured", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        tickWait = 6;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "gamesVisited=" + gamesVisited + " maxSeq=" + maxSeqObserved, now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private FuguCasinoScreen requireCasinoScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguCasinoScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguCasinoScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null ? "null" : client.gui.screen().getClass().getSimpleName()));
    }

    private static AbstractContainerScreen<?> requireOpenContainerWithTitle(
            Minecraft client, String titleFragment) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        return chest.getTitle().getString().contains(titleFragment) ? chest : null;
    }

    private static Slot slotAtIndex(AbstractContainerScreen<?> chest, int index) {
        if (chest == null || index < 0 || index >= chest.getMenu().slots.size()) {
            return null;
        }
        return chest.getMenu().slots.get(index);
    }

    private static void clickSlot(Minecraft client, AbstractContainerScreen<?> chest, int slotIndex) {
        if (client.gameMode == null || client.player == null) {
            throw new IllegalStateException("Cannot click container slot without gameMode/player");
        }
        client.gameMode.handleContainerInput(
                chest.getMenu().containerId, slotIndex, 0, ContainerInput.PICKUP, client.player);
    }

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    private static void hoverSlot(Minecraft client, AbstractContainerScreen<?> screen, Slot slot) {
        if (!(screen instanceof AbstractContainerScreenAccessor accessor) || slot == null) {
            return;
        }
        int guiX = accessor.fugu$leftPos() + slot.x + 8;
        int guiY = accessor.fugu$topPos() + slot.y + 8;
        double targetGuiX = guiX + 0.25;
        double targetGuiY = guiY + 0.25;
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = targetGuiX * window.getScreenWidth() / scaledW;
            double rawY = targetGuiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(targetGuiX, targetGuiY);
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
        LOG.error("clientBot casino-reborn failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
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
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"gamesVisited\": ").append(gamesVisited).append(",\n");
        sb.append("    \"maxSeqObserved\": ").append(maxSeqObserved).append("\n");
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
            if (i + 1 < stepResults.size()) sb.append(',');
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
            if (i + 1 < screenshots.size()) sb.append(',');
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
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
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
