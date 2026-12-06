package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.craft.WorkbenchPanelSnapshot;
import dev.fugu.companion.client.craft.WorkbenchPanelState;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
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
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ImageButton;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated 5-cut real-client multiplayer verification scenario for B-196 Crafting Table Companion
 * side panel, recipe-book responsiveness, live craft sync, manual collapse, and /menu craftlevel
 * direct jump.
 */
public final class WorkbenchPanelBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final long MIN_SCREENSHOT_BYTES = 10_240L;
    private static final int EXPECTED_SHOTS = 5;
    private static final BlockPos TABLE_POS = new BlockPos(10000, 150, 10002);

    private enum Phase {
        WAIT_JOIN_AND_SYNC,
        SETUP_WORLD_AND_ITEMS,
        OPEN_WORKBENCH,
        WAIT_WORKBENCH_OPEN,
        CUT01_SHOT_OPEN,
        CUT02_TOGGLE_RECIPE_BOOK_OPEN,
        CUT02_WAIT_SHIFT,
        CUT02_SHOT_RECIPE_OPEN,
        CUT02_CLOSE_RECIPE_BOOK,
        CUT03_PLACE_INGREDIENTS,
        CUT03_CLICK_CRAFT_OUTPUT,
        CUT03_WAIT_LIVE_SYNC,
        CUT03_SHOT_AFTER_CRAFT,
        CUT04_CLICK_COLLAPSE,
        CUT04_SHOT_COLLAPSED,
        CUT04_CLICK_EXPAND,
        CUT05_CLICK_JUMP_TO_MENU,
        CUT05_WAIT_MENU_CRAFTLEVEL,
        CUT05_SHOT_MENU_CRAFTLEVEL,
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

    private Phase phase = Phase.WAIT_JOIN_AND_SYNC;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private int failFlushTicks = -1;

    private int initialLeftPos;
    private int craftCountBefore;
    private int craftCountAfter;
    private String titleBefore = "";
    private String titleAfter = "";
    private String menuCraftSubtitle = "";

    public WorkbenchPanelBotScenario(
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
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            switch (phase) {
                case WAIT_JOIN_AND_SYNC -> tickWaitJoinAndSync(client, now);
                case SETUP_WORLD_AND_ITEMS -> tickSetupWorld(client);
                case OPEN_WORKBENCH -> tickOpenWorkbench(client);
                case WAIT_WORKBENCH_OPEN -> tickWaitWorkbenchOpen(client);
                case CUT01_SHOT_OPEN -> tickCut01Shot(client, now);
                case CUT02_TOGGLE_RECIPE_BOOK_OPEN -> tickCut02ToggleRecipeBook(client);
                case CUT02_WAIT_SHIFT -> tickCut02WaitShift(client);
                case CUT02_SHOT_RECIPE_OPEN -> tickCut02Shot(client, now);
                case CUT02_CLOSE_RECIPE_BOOK -> tickCut02CloseRecipeBook(client);
                case CUT03_PLACE_INGREDIENTS -> tickCut03PlaceIngredients(client);
                case CUT03_CLICK_CRAFT_OUTPUT -> tickCut03ClickCraftOutput(client);
                case CUT03_WAIT_LIVE_SYNC -> tickCut03WaitLiveSync(client);
                case CUT03_SHOT_AFTER_CRAFT -> tickCut03Shot(client, now);
                case CUT04_CLICK_COLLAPSE -> tickCut04ClickCollapse(client);
                case CUT04_SHOT_COLLAPSED -> tickCut04Shot(client, now);
                case CUT04_CLICK_EXPAND -> tickCut04ClickExpand(client);
                case CUT05_CLICK_JUMP_TO_MENU -> tickCut05ClickJump(client);
                case CUT05_WAIT_MENU_CRAFTLEVEL -> tickCut05WaitMenu(client);
                case CUT05_SHOT_MENU_CRAFTLEVEL -> tickCut05Shot(client, now);
                case CLEANUP -> tickCleanup(client);
                case FINISH -> tickFinish(client, now);
                case DONE -> {}
            }
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished && phase != Phase.DONE && phase != Phase.FINISH) {
            failAndStop(client, new IllegalStateException("Disconnected unexpectedly at phase=" + phase));
        }
    }

    private void tickWaitJoinAndSync(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.getConnection() == null) {
            return;
        }
        if (WorkbenchPanelState.get().snapshot() == null || !HubClientMod.state().isServerSupported()) {
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Sync missing (workbenchSnap="
                                + (WorkbenchPanelState.get().snapshot() != null)
                                + ", hubSupported="
                                + HubClientMod.state().isServerSupported()
                                + ")");
            }
            return;
        }
        WorkbenchPanelState.get().setCollapsed(false);
        recordPass(
                "00_join_and_sync",
                "craft_wb_s2c & hub hello synced on join (lv="
                        + WorkbenchPanelState.get().snapshot().level()
                        + ", count="
                        + WorkbenchPanelState.get().snapshot().craftCount()
                        + ")",
                now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.SETUP_WORLD_AND_ITEMS;
    }

    private void tickSetupWorld(Minecraft client) {
        sendCommand(client, "setblock 10000 149 10000 minecraft:stone");
        sendCommand(client, "setblock 10000 149 10001 minecraft:stone");
        sendCommand(client, "setblock 10000 149 10002 minecraft:stone");
        sendCommand(client, "setblock 10000 150 10002 minecraft:crafting_table");
        sendCommand(client, "tp " + user + " 10000.5 150 10000.5 0 20");
        sendCommand(client, "clear " + user);
        sendCommand(client, "give " + user + " minecraft:diamond 2");
        sendCommand(client, "give " + user + " minecraft:stick 1");
        subTicks = 0;
        tickWait = 16;
        phase = Phase.OPEN_WORKBENCH;
    }

    private void tickOpenWorkbench(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            throw new IllegalStateException("Missing player/gameMode when opening crafting table");
        }
        BlockHitResult hit =
                new BlockHitResult(Vec3.atCenterOf(TABLE_POS), Direction.UP, TABLE_POS, false);
        client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WAIT_WORKBENCH_OPEN;
    }

    private void tickWaitWorkbenchOpen(Minecraft client) {
        if (!(client.gui.screen() instanceof CraftingScreen screen)) {
            subTicks++;
            if (subTicks == 25) {
                LocalPlayer player = client.player;
                if (player != null && client.gameMode != null) {
                    BlockHitResult hit =
                            new BlockHitResult(Vec3.atCenterOf(TABLE_POS), Direction.UP, TABLE_POS, false);
                    client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
                }
            }
            if (subTicks > 80) {
                throw new IllegalStateException("CraftingScreen did not open");
            }
            return;
        }
        WorkbenchPanelSnapshot snap = WorkbenchPanelState.get().snapshot();
        if (snap == null) {
            throw new IllegalStateException("WorkbenchPanelSnapshot is null while CraftingScreen open");
        }
        craftCountBefore = snap.craftCount();
        titleBefore = screen.getTitle().getString();
        initialLeftPos =
                (screen instanceof AbstractContainerScreenAccessor acc) ? acc.fugu$leftPos() : 0;
        Button cta = findButtonContaining(screen, "付け直し");
        if (cta == null || !cta.visible) {
            throw new IllegalStateException("付け直し CTA button missing or invisible on CraftingScreen");
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CUT01_SHOT_OPEN;
    }

    private void tickCut01Shot(Minecraft client, long now) {
        requireCraftingScreen(client);
        captureScreenshot(client, "01-workbench-panel-open.png");
        recordPass(
                "01_workbench_panel_open",
                "title=" + titleBefore + " count=" + craftCountBefore + " leftPos=" + initialLeftPos,
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT02_TOGGLE_RECIPE_BOOK_OPEN;
    }

    private void tickCut02ToggleRecipeBook(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        ImageButton recipeBtn = findRecipeBookButton(screen);
        if (recipeBtn == null) {
            throw new IllegalStateException("Vanilla Recipe Book ImageButton not found on CraftingScreen");
        }
        clickWidget(client, screen, recipeBtn);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CUT02_WAIT_SHIFT;
    }

    private void tickCut02WaitShift(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        int curLeft =
                (screen instanceof AbstractContainerScreenAccessor acc)
                        ? acc.fugu$leftPos()
                        : initialLeftPos;
        if (curLeft <= initialLeftPos + 20) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException(
                        "Recipe book did not shift CraftingScreen leftPos (before="
                                + initialLeftPos
                                + ", now="
                                + curLeft
                                + ")");
            }
            return;
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT02_SHOT_RECIPE_OPEN;
    }

    private void tickCut02Shot(Minecraft client, long now) {
        CraftingScreen screen = requireCraftingScreen(client);
        int shiftedLeft =
                (screen instanceof AbstractContainerScreenAccessor acc) ? acc.fugu$leftPos() : 0;
        captureScreenshot(client, "02-workbench-recipe-book-open.png");
        recordPass(
                "02_workbench_recipe_book_open",
                "leftPos shifted " + initialLeftPos + " -> " + shiftedLeft,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT02_CLOSE_RECIPE_BOOK;
    }

    private void tickCut02CloseRecipeBook(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        ImageButton recipeBtn = findRecipeBookButton(screen);
        if (recipeBtn != null) {
            clickWidget(client, screen, recipeBtn);
        }
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CUT03_PLACE_INGREDIENTS;
    }

    private void tickCut03PlaceIngredients(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        CraftingMenu menu = screen.getMenu();
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            throw new IllegalStateException("Missing player/gameMode");
        }
        int diamondSlot = findMenuSlot(menu, Items.DIAMOND);
        int stickSlot = findMenuSlot(menu, Items.STICK);
        if (diamondSlot < 0 || stickSlot < 0) {
            throw new IllegalStateException(
                    "Missing ingredients in CraftingMenu (diamond=" + diamondSlot + ", stick=" + stickSlot + ")");
        }
        int cid = menu.containerId;
        // Pick up 2 diamonds, place 1 at grid slot 2 (top-center) and 1 at grid slot 5 (center).
        client.gameMode.handleContainerInput(cid, diamondSlot, 0, ContainerInput.PICKUP, player);
        client.gameMode.handleContainerInput(cid, 2, 1, ContainerInput.PICKUP, player);
        client.gameMode.handleContainerInput(cid, 5, 1, ContainerInput.PICKUP, player);
        // Pick up 1 stick, place at grid slot 8 (bottom-center).
        client.gameMode.handleContainerInput(cid, stickSlot, 0, ContainerInput.PICKUP, player);
        client.gameMode.handleContainerInput(cid, 8, 0, ContainerInput.PICKUP, player);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CUT03_CLICK_CRAFT_OUTPUT;
    }

    private void tickCut03ClickCraftOutput(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        CraftingMenu menu = screen.getMenu();
        LocalPlayer player = client.player;
        if (player == null || client.gameMode == null) {
            throw new IllegalStateException("Missing player/gameMode");
        }
        ItemStack result = menu.slots.get(0).getItem();
        if (result.isEmpty() || !result.is(Items.DIAMOND_SWORD)) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Craft output did not populate DIAMOND_SWORD");
            }
            return;
        }
        // Shift-click craft output so sword enters inventory while CraftingScreen stays open.
        client.gameMode.handleContainerInput(
                menu.containerId, 0, 0, ContainerInput.QUICK_MOVE, player);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_WAIT_LIVE_SYNC;
    }

    private void tickCut03WaitLiveSync(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        WorkbenchPanelSnapshot snap = WorkbenchPanelState.get().snapshot();
        if (snap == null || snap.craftCount() <= craftCountBefore) {
            subTicks++;
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Workbench side panel did not live-sync after craft (before="
                                + craftCountBefore
                                + ", current="
                                + (snap == null ? -1 : snap.craftCount())
                                + ")");
            }
            return;
        }
        craftCountAfter = snap.craftCount();
        titleAfter = screen.getTitle().getString();
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT03_SHOT_AFTER_CRAFT;
    }

    private void tickCut03Shot(Minecraft client, long now) {
        requireCraftingScreen(client);
        captureScreenshot(client, "03-workbench-after-craft-live-sync.png");
        recordPass(
                "03_workbench_after_craft_live_sync",
                "count " + craftCountBefore + " -> " + craftCountAfter + ", title=" + titleAfter,
                now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_CLICK_COLLAPSE;
    }

    private void tickCut04ClickCollapse(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        Button collapseBtn = findButtonContaining(screen, "◀");
        if (collapseBtn == null || !collapseBtn.visible) {
            throw new IllegalStateException("Collapse button ◀ not found");
        }
        clickWidget(client, screen, collapseBtn);
        if (!WorkbenchPanelState.get().isCollapsed()) {
            throw new IllegalStateException("Clicking ◀ did not set collapsed=true");
        }
        moveCursorTo(client, screen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT04_SHOT_COLLAPSED;
    }

    private void tickCut04Shot(Minecraft client, long now) {
        requireCraftingScreen(client);
        captureScreenshot(client, "04-workbench-panel-collapsed.png");
        recordPass("04_workbench_panel_collapsed", "Side panel collapsed cleanly to Lv chip", now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.CUT04_CLICK_EXPAND;
    }

    private void tickCut04ClickExpand(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        Button expandBtn = findButtonContaining(screen, "▶");
        if (expandBtn == null || !expandBtn.visible) {
            throw new IllegalStateException("Expand button ▶ not found while collapsed");
        }
        clickWidget(client, screen, expandBtn);
        if (WorkbenchPanelState.get().isCollapsed()) {
            throw new IllegalStateException("Clicking ▶ did not set collapsed=false");
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_CLICK_JUMP_TO_MENU;
    }

    private void tickCut05ClickJump(Minecraft client) {
        CraftingScreen screen = requireCraftingScreen(client);
        Button ctaBtn = findButtonContaining(screen, "付け直し");
        if (ctaBtn == null || !ctaBtn.visible) {
            throw new IllegalStateException("付け直し button not found after re-expand");
        }
        clickWidget(client, screen, ctaBtn);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.CUT05_WAIT_MENU_CRAFTLEVEL;
    }

    private void tickCut05WaitMenu(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen hubScreen)) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "HubMenuScreen did not open after clicking 付け直し・詳細 (actual="
                                + (client.gui.screen() == null
                                        ? "null"
                                        : client.gui.screen().getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        if (view == null || !"craftlevel".equals(view.entryId())) {
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "HubMenuScreen did not load craftlevel panel (selected="
                                + HubClientMod.state().selectedEntryId()
                                + ", view="
                                + (view == null ? "null" : view.entryId())
                                + ")");
            }
            return;
        }
        menuCraftSubtitle = view.subtitle() == null ? "" : view.subtitle();
        moveCursorTo(client, hubScreen, 4.0, 4.0);
        clearClientChat(client);
        clearVanillaToasts(client);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.CUT05_SHOT_MENU_CRAFTLEVEL;
    }

    private void tickCut05Shot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HubMenuScreen)) {
            throw new IllegalStateException("Expected HubMenuScreen on Cut 5");
        }
        captureScreenshot(client, "05-workbench-jump-to-menu-craftlevel.png");
        recordPass(
                "05_workbench_jump_to_menu_craftlevel",
                "Direct jump to /menu craftlevel succeeded (subtitle=" + menuCraftSubtitle + ")",
                now);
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
        recordPass("cleanup_and_verify", "5 screenshots verified (>10KB) and world cleaned up", now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static CraftingScreen requireCraftingScreen(Minecraft client) {
        if (client.gui.screen() instanceof CraftingScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected CraftingScreen, actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private static Button findButtonContaining(Screen screen, String needle) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button btn && widget.getMessage().getString().contains(needle)) {
                return btn;
            }
        }
        return null;
    }

    private static ImageButton findRecipeBookButton(Screen screen) {
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof ImageButton img && widget.visible) {
                return img;
            }
        }
        return null;
    }

    private static int findMenuSlot(CraftingMenu menu, Item target) {
        for (int i = 10; i < menu.slots.size(); i++) {
            ItemStack stack = menu.slots.get(i).getItem();
            if (!stack.isEmpty() && stack.is(target)) {
                return i;
            }
        }
        return -1;
    }

    private static void clickWidget(Minecraft client, Screen screen, AbstractWidget widget) {
        double cx = widget.getX() + widget.getWidth() * 0.5;
        double cy = widget.getY() + widget.getHeight() * 0.5;
        moveCursorTo(client, screen, cx, cy);
        screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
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
                Method m =
                        MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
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
        LOG.error("clientBot workbench-panel failed at phase={}: {}", phase, msg, t);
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
        if (client == null) {
            return;
        }
        try {
            WorkbenchPanelState.get().setCollapsed(false);
            client.options.setCameraType(CameraType.FIRST_PERSON);
            closeCurrentScreen(client);
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().sendCommand("setblock 10000 150 10002 minecraft:air");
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
        sb.append("  \"host\": \"").append(escapeJson(host)).append("\",\n");
        sb.append("  \"port\": \"").append(escapeJson(port)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"durationMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"craftCountBefore\": ").append(craftCountBefore).append(",\n");
        sb.append("  \"craftCountAfter\": ").append(craftCountAfter).append(",\n");
        sb.append("  \"workbenchTitleBefore\": \"").append(escapeJson(titleBefore)).append("\",\n");
        sb.append("  \"workbenchTitleAfter\": \"").append(escapeJson(titleAfter)).append("\",\n");
        sb.append("  \"menuCraftSubtitle\": \"").append(escapeJson(menuCraftSubtitle)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult sr = stepResults.get(i);
            sb.append("    {\"name\":\"")
                    .append(escapeJson(sr.name()))
                    .append("\",\"status\":\"")
                    .append(escapeJson(sr.status()))
                    .append("\",\"detail\":\"")
                    .append(escapeJson(sr.detail()))
                    .append("\",\"durationMs\":")
                    .append(sr.durationMs())
                    .append("}")
                    .append(i + 1 < stepResults.size() ? "," : "")
                    .append("\n");
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord sc = screenshots.get(i);
            sb.append("    {\"name\":\"")
                    .append(escapeJson(sc.name()))
                    .append("\",\"path\":\"")
                    .append(escapeJson(sc.path()))
                    .append("\",\"bytes\":")
                    .append(sc.bytes())
                    .append("}")
                    .append(i + 1 < screenshots.size() ? "," : "")
                    .append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
