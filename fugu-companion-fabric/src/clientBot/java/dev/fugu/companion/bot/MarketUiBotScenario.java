package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketSnapshot;
import dev.fugu.companion.client.market.MarketSnapshot.InstrumentRow;
import dev.fugu.companion.fabric.client.MarketNetworking;
import dev.fugu.companion.fabric.client.MarketTerminalScreen;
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

/** Automated real-client screenshot scenario for B-157 FuguMarket Phase 3 Companion UI, NEWS toast, and /menu slot 51. */
public final class MarketUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;

    private enum Phase {
        JOIN_AND_PREPARE,
        PREP_SETTLE_WAIT,
        MENU_OPEN_WAIT,
        MENU_SHOT,
        NEWS_FROM_MENU_WAIT,
        NEWS_TOGGLE_WAIT,
        NEWS_SHOT,
        FUGU_CANDLE_WAIT,
        FUGU_CANDLE_SHOT,
        EURUSD_LINE_WAIT,
        EURUSD_LINE_SHOT,
        USDJPY_CANDLE_WAIT,
        USDJPY_CANDLE_SHOT,
        PORTFOLIO_WAIT,
        PORTFOLIO_SHOT,
        ORDERS_WAIT,
        ORDERS_SHOT,
        TOAST_TRIGGER,
        TOAST_WAIT,
        TOAST_SHOT,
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
    private boolean prepSent;
    private int failFlushTicks = -1;

    private int instrumentsObserved;
    private int eurusdCandlesObserved;
    private int usdjpyCandlesObserved;
    private int newsCountObserved;
    private int toastCountObserved;

    public MarketUiBotScenario(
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
            if (!"market-ui".equals(scenario)) {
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
            case PREP_SETTLE_WAIT -> tickPrepSettleWait(client);
            case MENU_OPEN_WAIT -> tickMenuOpenWait(client);
            case MENU_SHOT -> tickMenuShot(client, now);
            case NEWS_FROM_MENU_WAIT -> tickNewsFromMenuWait(client);
            case NEWS_TOGGLE_WAIT -> tickNewsToggleWait(client);
            case NEWS_SHOT -> tickNewsShot(client, now);
            case FUGU_CANDLE_WAIT -> tickFuguCandleWait(client);
            case FUGU_CANDLE_SHOT -> tickFuguCandleShot(client, now);
            case EURUSD_LINE_WAIT -> tickEurUsdLineWait(client);
            case EURUSD_LINE_SHOT -> tickEurUsdLineShot(client, now);
            case USDJPY_CANDLE_WAIT -> tickUsdJpyCandleWait(client);
            case USDJPY_CANDLE_SHOT -> tickUsdJpyCandleShot(client, now);
            case PORTFOLIO_WAIT -> tickPortfolioWait(client);
            case PORTFOLIO_SHOT -> tickPortfolioShot(client, now);
            case ORDERS_WAIT -> tickOrdersWait(client);
            case ORDERS_SHOT -> tickOrdersShot(client, now);
            case TOAST_TRIGGER -> tickToastTrigger(client);
            case TOAST_WAIT -> tickToastWait(client, now);
            case TOAST_SHOT -> tickToastShot(client, now);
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
        if (!prepSent) {
            sendCommand(client, "kabu news notify off");
            sendCommand(client, "kabu buy FUGU 200");
            sendCommand(client, "kabu admin tick");
            prepSent = true;
            subTicks = 0;
            tickWait = 25;
            phase = Phase.PREP_SETTLE_WAIT;
        }
    }

    private void tickPrepSettleWait(Minecraft client) {
        clearVanillaToasts(client);
        clearClientChat(client);
        MarketClientState.get().clearToasts();
        sendCommand(client, "menu");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MENU_OPEN_WAIT;
    }

    private void tickMenuOpenWait(Minecraft client) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "menu");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("/menu GUI did not open");
            }
            return;
        }
        Slot newsSlot = slotAtIndex(chest, 51);
        if (newsSlot == null || !newsSlot.hasItem() || !newsSlot.getItem().is(Items.PAPER)) {
            throw new IllegalStateException("Expected PAPER 市場NEWS板 button at /menu slot 51");
        }
        String title = newsSlot.getItem().getHoverName().getString();
        if (!title.contains("市場NEWS板")) {
            throw new IllegalStateException("Unexpected /menu slot 51 title: " + title);
        }
        hoverSlot(client, chest, newsSlot);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.MENU_SHOT;
    }

    private void tickMenuShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = requireOpenContainerWithTitle(client, "ふぐメニュー");
        if (chest == null) {
            throw new IllegalStateException("/menu GUI closed before screenshot");
        }
        Slot newsSlot = slotAtIndex(chest, 51);
        if (newsSlot == null || !newsSlot.hasItem()) {
            throw new IllegalStateException("/menu slot 51 disappeared before screenshot");
        }
        hoverSlot(client, chest, newsSlot);
        clearVanillaToasts(client);
        captureScreenshot(client, "01-menu-market-news-button.png");
        recordPass("menu_market_news_slot51", "slot51=" + newsSlot.getItem().getHoverName().getString(), now);
        clickSlot(client, chest, 51);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.NEWS_FROM_MENU_WAIT;
    }

    private void tickNewsFromMenuWait(Minecraft client) {
        if (!(client.gui.screen() instanceof MarketTerminalScreen screen)
                || !MarketClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "kabu news");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("MarketTerminalScreen did not open from /menu slot 51");
            }
            return;
        }
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!MarketSnapshot.TAB_NEWS.equals(snap.tab()) || snap.instruments().size() != 11) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Expected NEWS tab with 11 instruments (tab="
                                + snap.tab()
                                + ", instruments="
                                + snap.instruments().size()
                                + ")");
            }
            return;
        }
        verifyTerminalTabChrome(screen);
        instrumentsObserved = snap.instruments().size();
        newsCountObserved = snap.news().size();
        if (snap.newsNotifyEnabled()) {
            throw new IllegalStateException("Expected NEWS notify OFF initially");
        }
        screen.toggleNewsNotifyForTest();
        subTicks = 0;
        tickWait = 2;
        phase = Phase.NEWS_TOGGLE_WAIT;
    }

    private static void verifyTerminalTabChrome(MarketTerminalScreen screen) {
        boolean hasChart = false;
        boolean hasPortfolio = false;
        boolean hasOrders = false;
        boolean hasNews = false;
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn) {
                switch (btn.getMessage().getString().trim()) {
                    case "チャート・売買" -> hasChart = true;
                    case "保有・配当" -> hasPortfolio = true;
                    case "予約・指値" -> hasOrders = true;
                    case "NEWS板" -> hasNews = true;
                    default -> {}
                }
            }
        }
        if (!hasChart || !hasPortfolio || !hasOrders || !hasNews) {
            throw new IllegalStateException(
                    "Missing expected market tab buttons (chart="
                            + hasChart
                            + ", portfolio="
                            + hasPortfolio
                            + ", orders="
                            + hasOrders
                            + ", news="
                            + hasNews
                            + ")");
        }
    }

    private void tickNewsToggleWait(Minecraft client) {
        requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!snap.newsNotifyEnabled()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("NEWS notify toggle did not switch to ON");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.NEWS_SHOT;
    }

    private void tickNewsShot(Minecraft client, long now) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "07-market-terminal-news-board.png");
        recordPass(
                "market_terminal_news_board",
                "news=" + snap.news().size() + " notify=" + snap.newsNotifyEnabled(),
                now);
        screen.selectInstrumentForTest("FUGU");
        screen.switchTabForTest(MarketSnapshot.TAB_CHART);
        screen.setLineChartModeForTest(false);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.FUGU_CANDLE_WAIT;
    }

    private void tickFuguCandleWait(Minecraft client) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!MarketSnapshot.TAB_CHART.equals(snap.tab()) || !"FUGU".equalsIgnoreCase(snap.selectedId())) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectInstrumentForTest("FUGU");
                screen.switchTabForTest(MarketSnapshot.TAB_CHART);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("FUGU CHART view did not load");
            }
            return;
        }
        screen.setLineChartModeForTest(false);
        if (!snap.candles().isEmpty()) {
            screen.setHoveredCandleIndexForTest(snap.candles().size() - 1);
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.FUGU_CANDLE_SHOT;
    }

    private void tickFuguCandleShot(Minecraft client, long now) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "02-market-terminal-fugu-candle.png");
        recordPass(
                "market_terminal_fugu_candle",
                "candles=" + snap.candles().size() + " tf=" + snap.timeframe(),
                now);
        screen.setHoveredCandleIndexForTest(null);
        screen.selectInstrumentForTest("EURUSD");
        screen.setLineChartModeForTest(true);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.EURUSD_LINE_WAIT;
    }

    private void tickEurUsdLineWait(Minecraft client) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!"EURUSD".equalsIgnoreCase(snap.selectedId())) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectInstrumentForTest("EURUSD");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("EURUSD view did not load");
            }
            return;
        }
        InstrumentRow sel = snap.selectedInstrument();
        if (sel == null || !sel.fx() || !sel.creditLine().contains("ECB")) {
            throw new IllegalStateException("EURUSD missing FX/ECB credit metadata");
        }
        eurusdCandlesObserved = snap.candles().size();
        screen.setLineChartModeForTest(true);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.EURUSD_LINE_SHOT;
    }

    private void tickEurUsdLineShot(Minecraft client, long now) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "03-market-terminal-eurusd-line.png");
        recordPass(
                "market_terminal_eurusd_line",
                "candles=" + snap.candles().size() + " official=" + snap.selectedInstrument().officialToken(),
                now);
        screen.selectInstrumentForTest("USDJPY");
        screen.setLineChartModeForTest(false);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.USDJPY_CANDLE_WAIT;
    }

    private void tickUsdJpyCandleWait(Minecraft client) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!"USDJPY".equalsIgnoreCase(snap.selectedId())) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectInstrumentForTest("USDJPY");
            }
            if (subTicks > 50) {
                throw new IllegalStateException("USDJPY view did not load");
            }
            return;
        }
        InstrumentRow sel = snap.selectedInstrument();
        if (sel == null || !sel.fx() || !sel.creditLine().contains("日本銀行")) {
            throw new IllegalStateException("USDJPY missing FX/BOJ credit metadata");
        }
        usdjpyCandlesObserved = snap.candles().size();
        screen.setLineChartModeForTest(false);
        if (!snap.candles().isEmpty()) {
            screen.setHoveredCandleIndexForTest(snap.candles().size() - 1);
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.USDJPY_CANDLE_SHOT;
    }

    private void tickUsdJpyCandleShot(Minecraft client, long now) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "04-market-terminal-usdjpy-candle.png");
        recordPass(
                "market_terminal_usdjpy_candle",
                "candles=" + snap.candles().size() + " official=" + snap.selectedInstrument().officialToken(),
                now);
        screen.setHoveredCandleIndexForTest(null);
        screen.switchTabForTest(MarketSnapshot.TAB_PORTFOLIO);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PORTFOLIO_WAIT;
    }

    private void tickPortfolioWait(Minecraft client) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!MarketSnapshot.TAB_PORTFOLIO.equals(snap.tab())) {
            subTicks++;
            if (subTicks == 15) {
                screen.switchTabForTest(MarketSnapshot.TAB_PORTFOLIO);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("PORTFOLIO tab did not load");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.PORTFOLIO_SHOT;
    }

    private void tickPortfolioShot(Minecraft client, long now) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "05-market-terminal-portfolio-dividend.png");
        recordPass(
                "market_terminal_portfolio",
                "holdings=" + snap.holdings().size() + " estDiv=" + snap.dividend().nextEstimatedMinor(),
                now);
        // Place a real SAKURA limit-buy over fugu:market_c2s before viewing ORDERS tab
        long sakuraMinor = 10_000L;
        for (InstrumentRow r : snap.instruments()) {
            if ("SAKURA".equalsIgnoreCase(r.id()) && r.unitMinor() > 0L) {
                sakuraMinor = r.unitMinor();
                break;
            }
        }
        long targetCoins = Math.max(10L, (sakuraMinor / 100L) - 5L);
        MarketNetworking.limitBuy("SAKURA", 100L, Long.toString(targetCoins));
        screen.switchTabForTest(MarketSnapshot.TAB_ORDERS);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.ORDERS_WAIT;
    }

    private void tickOrdersWait(Minecraft client) {
        MarketTerminalScreen screen = requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        if (!MarketSnapshot.TAB_ORDERS.equals(snap.tab()) || snap.pendings().isEmpty()) {
            subTicks++;
            if (subTicks == 15) {
                screen.switchTabForTest(MarketSnapshot.TAB_ORDERS);
            }
            if (subTicks > 55) {
                throw new IllegalStateException("ORDERS tab did not show pending limit order");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.ORDERS_SHOT;
    }

    private void tickOrdersShot(Minecraft client, long now) {
        requireTerminalScreen(client);
        MarketSnapshot snap = MarketClientState.get().snapshot();
        clearVanillaToasts(client);
        captureScreenshot(client, "06-market-terminal-orders-limit.png");
        recordPass("market_terminal_orders", "pendings=" + snap.pendings().size(), now);
        closeCurrentScreen(client);
        clearClientChat(client);
        clearVanillaToasts(client);
        MarketClientState.get().clearToasts();
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 -8");
        subTicks = 0;
        tickWait = 5;
        phase = Phase.TOAST_TRIGGER;
    }

    private void tickToastTrigger(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(
                client,
                "kabu admin news ふぐ水産が新航路を開設 | 交易量増加により市場の注目が集まっています");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.TOAST_WAIT;
    }

    private void tickToastWait(Minecraft client, long now) {
        int active = MarketClientState.get().activeToastCount(now);
        if (active < 1) {
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException("Market NEWS toast packet was not received");
            }
            return;
        }
        toastCountObserved = active;
        // Wait 8 ticks (~400ms) so the 240ms slide-in animation finishes cleanly
        subTicks = 0;
        tickWait = 8;
        phase = Phase.TOAST_SHOT;
    }

    private void tickToastShot(Minecraft client, long now) {
        if (MarketClientState.get().activeToastCount(now) < 1) {
            throw new IllegalStateException("Market NEWS toast expired before screenshot");
        }
        clearVanillaToasts(client);
        captureScreenshot(client, "08-world-market-news-toast.png");
        recordPass("world_market_news_toast", "activeToasts=" + toastCountObserved, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CLEANUP;
    }

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        sendCommand(client, "kabu news notify off");
        sendCommand(client, "kabu cancel SAKURA");
        MarketClientState.get().clearToasts();
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass("cleanup", "notify restored OFF and test limit cancelled", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private MarketTerminalScreen requireTerminalScreen(Minecraft client) {
        if (client.gui.screen() instanceof MarketTerminalScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected MarketTerminalScreen at phase="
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot market-ui failed at phase={}: {}", phase, msg, t);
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
        failFlushTicks = 3;
    }

    private void bestEffortCleanup(Minecraft client) {
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            client.getConnection().sendCommand("kabu news notify off");
            client.getConnection().sendCommand("kabu cancel SAKURA");
        } catch (Throwable ignored) {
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
        sb.append("    \"instrumentsObserved\": ").append(instrumentsObserved).append(",\n");
        sb.append("    \"eurusdCandlesObserved\": ").append(eurusdCandlesObserved).append(",\n");
        sb.append("    \"usdjpyCandlesObserved\": ").append(usdjpyCandlesObserved).append(",\n");
        sb.append("    \"newsCountObserved\": ").append(newsCountObserved).append(",\n");
        sb.append("    \"toastCountObserved\": ").append(toastCountObserved).append("\n");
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
