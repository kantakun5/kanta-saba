package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.cooking.CookingLayoutMath;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.fabric.client.cooking.CookingNetworking;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.cooking.CookingVisualGpuCache;
import dev.fugu.companion.fabric.client.cooking.FuguCookingScreen;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated real-client OpenGL screenshot scenario for B-240 cooking UI: /menu inline panel,
 * FuguCookingScreen 6 tabs (classic / AI / consult / studio x2 / shop / settings), /cook classic
 * 54-slot chest GUI, and the seeded custom PNG dish held in first person.
 */
public final class CookingUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 220_000L;
    private static final long SHOWCASE_HARD_TIMEOUT_MS = 320_000L;
    private static final int PLAYER_INV_SLOTS = 36;
    private static final int CLEAN_FRAME_TICKS = 6;

    private record ShowcaseDish(String id, String visualKey, String name) {}

    private record ShowcasePlacement(String command, BlockPos support, boolean sneak) {}

    private static final List<ShowcaseDish> SHOWCASE_DISHES =
            List.of(
                    new ShowcaseDish("b247_ramen", "ai:b247_ramen", "特製濃厚豚骨チャーシューメン ★★★"),
                    new ShowcaseDish("b247_parfait", "ai:b247_parfait", "苺たっぷり豪華フルーツパフェ ★★★"),
                    new ShowcaseDish("b247_hamburg", "ai:b247_hamburg", "鉄板じゅうじゅう目玉焼きハンバーグ ★★★"),
                    new ShowcaseDish("b247_pizza", "ai:b247_pizza", "とろけるチーズのマルゲリータピザ ★★★"),
                    new ShowcaseDish("b247_sushi", "ai:b247_sushi", "特選ふぐ刺しと握り寿司の盛り合わせ ★★★"));

    private static final List<String> SHOWCASE_VISUAL_KEYS =
            List.of("ai:b247_ramen", "ai:b247_parfait", "ai:b247_hamburg", "ai:b247_pizza", "ai:b247_sushi");

    private enum Phase {
        JOIN_AND_PREPARE,
        PREP_SETTLE_WAIT,
        MENU_OPEN_WAIT,
        MENU_SHOT,
        COOK_OPEN_WAIT,
        CLASSIC_SHOT,
        AI_WAIT,
        AI_SHOT,
        CONSULT_WAIT,
        CONSULT_SHOT,
        STUDIO_WAIT,
        STUDIO_SHOT,
        STUDIO_ROTATED_SHOT,
        SHOP_WAIT,
        SHOP_SHOT,
        SETTINGS_WAIT,
        SETTINGS_SHOT,
        CLASSIC_CHEST_WAIT,
        CLASSIC_CHEST_SHOT,
        WORLD_POSE,
        WORLD_SHOT,
        SHOWCASE_VISUAL_WAIT,
        SHOWCASE_KITCHEN_SETUP,
        SHOWCASE_KITCHEN_SHOT,
        SHOWCASE_BANQUET_SETUP,
        SHOWCASE_BANQUET_SHOT,
        SHOWCASE_CLOSEUP_SETUP,
        SHOWCASE_CLOSEUP_SHOT,
        SHOWCASE_AI_WAIT,
        SHOWCASE_AI_SHOT,
        SHOWCASE_ROTATE,
        SHOWCASE_PARFAIT_WAIT,
        SHOWCASE_PARFAIT_SHOT,
        SHOWCASE_STUDIO_WAIT,
        SHOWCASE_STUDIO_SHOT,
        CLEAN_FRAME_WAIT,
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
    private final boolean showcaseMode;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private Phase afterCleanPhase = Phase.DONE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int cleanTicks;
    private int subTicks;
    private boolean finished;
    private boolean lifeModeSent;
    private boolean stageBuilt;
    private boolean stageTpSent;
    private int stagePrepTicks;
    private int studioArtWaitTicks;
    private boolean seedSent;
    private int prepWaitTicks;
    private int failFlushTicks = -1;

    private int classicItemsObserved;
    private int discoveredObserved;
    private int aiItemsObserved;
    private int shopItemsObserved;
    private int customArtsObserved;
    private boolean seededVisualCached;
    private String seededVisualKey = "";
    private String seededItemDisplayName = "";
    private boolean packAccepted;
    private boolean packLoaded;
    private int packWaitTicks;
    private int overlayClearTicks;
    private boolean worldStageBuilt;
    private int worldStagePrepTicks;
    private int worldEntityWaitTicks;
    private int worldSettleTicks;
    private boolean worldSlotSwitchedForName;
    private int worldFrameCount;
    private int worldDisplayCount;
    private int worldDropCount;
    private int showcaseVisualWaitTicks;
    private int showcaseStep;
    private int showcasePlaceIndex;
    private int showcasePlaceStage;
    private int showcasePlaceWaitTicks;
    private int banquetDishIndex;
    private int banquetStage;
    private int banquetGiveWaitTicks;
    private int closeupStage;
    private int rotIndex;
    private int rotStage;
    private boolean showcaseAiSent;
    private boolean showcaseParfaitSent;
    private boolean showcaseStudioSent;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public CookingUiBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        this.showcaseMode = isShowcaseModeEnabled();
    }

    private static boolean isShowcaseModeEnabled() {
        if ("1".equals(System.getenv("FUGU_BOT_COOKING_SHOWCASE"))) {
            return true;
        }
        return "true".equalsIgnoreCase(System.getProperty("fugu.bot.cookingShowcase", ""));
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
            long hardTimeoutMs = showcaseMode ? SHOWCASE_HARD_TIMEOUT_MS : HARD_TIMEOUT_MS;
            if (now - startedAtMs > hardTimeoutMs) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + hardTimeoutMs + " ms) at phase=" + phase);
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
            if (showcaseMode
                    && packLoaded
                    && phase != Phase.CLEANUP
                    && phase != Phase.FINISH
                    && phase != Phase.DONE) {
                if (client.gui.overlay() != null || !isCookingResourcePackLoaded(client)) {
                    overlayClearTicks = 0;
                    if (phase == Phase.CLEAN_FRAME_WAIT) {
                        cleanTicks = CLEAN_FRAME_TICKS;
                    }
                    return;
                }
                if (overlayClearTicks < 40) {
                    overlayClearTicks++;
                    return;
                }
            }
            if (!"cooking-ui".equals(scenario)) {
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
            case COOK_OPEN_WAIT -> tickCookOpenWait(client);
            case CLASSIC_SHOT -> tickClassicShot(client, now);
            case AI_WAIT -> tickAiWait(client);
            case AI_SHOT -> tickAiShot(client, now);
            case CONSULT_WAIT -> tickConsultWait(client);
            case CONSULT_SHOT -> tickConsultShot(client, now);
            case STUDIO_WAIT -> tickStudioWait(client);
            case STUDIO_SHOT -> tickStudioShot(client, now);
            case STUDIO_ROTATED_SHOT -> tickStudioRotatedShot(client, now);
            case SHOP_WAIT -> tickShopWait(client);
            case SHOP_SHOT -> tickShopShot(client, now);
            case SETTINGS_WAIT -> tickSettingsWait(client);
            case SETTINGS_SHOT -> tickSettingsShot(client, now);
            case CLASSIC_CHEST_WAIT -> tickClassicChestWait(client);
            case CLASSIC_CHEST_SHOT -> tickClassicChestShot(client, now);
            case WORLD_POSE -> tickWorldPose(client);
            case WORLD_SHOT -> tickWorldShot(client, now);
            case SHOWCASE_VISUAL_WAIT -> tickShowcaseVisualWait(client);
            case SHOWCASE_KITCHEN_SETUP -> tickShowcaseKitchenSetup(client);
            case SHOWCASE_KITCHEN_SHOT -> tickShowcaseKitchenShot(client, now);
            case SHOWCASE_BANQUET_SETUP -> tickShowcaseBanquetSetup(client);
            case SHOWCASE_BANQUET_SHOT -> tickShowcaseBanquetShot(client, now);
            case SHOWCASE_CLOSEUP_SETUP -> tickShowcaseCloseupSetup(client);
            case SHOWCASE_CLOSEUP_SHOT -> tickShowcaseCloseupShot(client, now);
            case SHOWCASE_AI_WAIT -> tickShowcaseAiWait(client);
            case SHOWCASE_AI_SHOT -> tickShowcaseAiShot(client, now);
            case SHOWCASE_ROTATE -> tickShowcaseRotate(client);
            case SHOWCASE_PARFAIT_WAIT -> tickShowcaseParfaitWait(client);
            case SHOWCASE_PARFAIT_SHOT -> tickShowcaseParfaitShot(client, now);
            case SHOWCASE_STUDIO_WAIT -> tickShowcaseStudioWait(client);
            case SHOWCASE_STUDIO_SHOT -> tickShowcaseStudioShot(client, now);
            case CLEAN_FRAME_WAIT -> tickCleanFrameWait(client);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        var player = client.player;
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
        // Wait for the server resource pack (accepted in acceptPackConfirmIfOpen) to finish
        // reloading before any screenshot: without it every cooking item model/texture is
        // the purple-black checker. Bounded independently of the join-prep sword wait.
        if (!isCookingResourcePackLoaded(client)) {
            packWaitTicks++;
            if (packWaitTicks % 100 == 0) {
                LOG.info(
                        "Waiting for FuguUnifiedPack.zip resource reload (ticks={}, packAccepted={})",
                        packWaitTicks,
                        packAccepted);
            }
            if (packWaitTicks > 1000) {
                throw new IllegalStateException(
                        "FuguUnifiedPack.zip resource pack did not load within 1000 ticks (missing fugu_cooking:items/cafe_counter.json or overlay active, packAccepted="
                                + packAccepted
                                + ", overlay="
                                + (client.gui.overlay() == null
                                        ? "null"
                                        : client.gui.overlay().getClass().getSimpleName())
                                + ")");
            }
            return;
        }
        if (!packLoaded) {
            packLoaded = true;
            LOG.info("FuguUnifiedPack.zip resource pack loaded in {} ticks", packWaitTicks);
        }
        prepWaitTicks++;
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD) || prepWaitTicks < 30) {
            if (prepWaitTicks > 140) {
                throw new IllegalStateException("RCON join-prep (DIAMOND_SWORD) did not complete");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        client.options.setCameraType(CameraType.FIRST_PERSON);

        if (!stageBuilt) {
            if (!stageTpSent) {
                // Teleport FIRST (with slow falling so the bot cannot plummet while the
                // target chunks stream in); /fill into unloaded chunks would silently fail.
                sendCommand(client, "effect clear @s");
                sendCommand(client, "team leave @s");
                sendCommand(client, "effect give @s minecraft:slow_falling 60 0 true");
                sendCommand(client, "tp @s 10300.5 150 10299.5 0 8");
                stageTpSent = true;
                stagePrepTicks = 0;
                return;
            }
            stagePrepTicks++;
            if (!isStageAreaLoaded(client) || stagePrepTicks < 20) {
                if (stagePrepTicks > 200) {
                    throw new IllegalStateException("Cooking stage chunks did not load at 10300,150,10299");
                }
                return;
            }
            if (showcaseMode) {
                buildShowcaseCookingStage(client);
            } else {
                buildCookingStage(client);
            }
            sendCommand(client, "effect clear @s");
            sendCommand(client, "tp @s 10300.5 150 10299.5 0 8");
            stageBuilt = true;
            tickWait = 6;
            return;
        }
        if (!seedSent) {
            if (showcaseMode) {
                sendCommand(client, "cook admin setrank " + user + " 10");
                sendCommand(client, "cook admin giveing " + user + " rice 4");
                sendCommand(client, "cook admin giveing " + user + " tomato 2");
                sendCommand(client, "cook admin giveing " + user + " onion 2");
                sendCommand(client, "cook admin giveing " + user + " chili 1");
                CookingNetworking.requestVisual(SHOWCASE_VISUAL_KEYS);
                seedSent = true;
                subTicks = 0;
                showcaseVisualWaitTicks = 0;
                tickWait = 20;
                phase = Phase.SHOWCASE_VISUAL_WAIT;
                return;
            }
            // 24x24-ish seeded test PNG art + the dish item carrying its visual_id, plus
            // a few ingredients so the chef consult tab has something to work with.
            sendCommand(client, "cook admin visual-seed-png " + user + " Botテスト料理");
            sendCommand(client, "cook admin giveing " + user + " rice 4");
            sendCommand(client, "cook admin giveing " + user + " tomato 2");
            sendCommand(client, "cook admin giveing " + user + " onion 2");
            sendCommand(client, "cook admin giveing " + user + " chili 1");
            seedSent = true;
            subTicks = 0;
            tickWait = 20;
            phase = Phase.PREP_SETTLE_WAIT;
        }
    }

    private void tickPrepSettleWait(Minecraft client) {
        if (!HubClientMod.state().isServerSupported()) {
            subTicks++;
            if (subTicks == 15) {
                HubNetworking.sendHello();
            }
            if (subTicks > 60) {
                throw new IllegalStateException("HubClientMod did not complete handshake with fugu-command-hub");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        sendCommand(client, "menu");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.MENU_OPEN_WAIT;
    }

    private void tickMenuOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HubMenuScreen screen)) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "menu");
            }
            if (subTicks > 65) {
                throw new IllegalStateException("HubMenuScreen did not open via /menu");
            }
            return;
        }
        var state = HubClientMod.state();
        if (!"gear".equals(state.activeTab())) {
            screen.selectTabForTest("gear");
        }
        String selId = state.selectedEntry().map(HubMenuModel.Entry::id).orElse("");
        if (!"cooking".equals(selId)) {
            screen.selectEntryForTest("cooking");
        }
        HubMenuModel.PanelView view = state.activePanelView();
        boolean viewOk = view != null && "cooking".equals(view.entryId());
        if (!viewOk) {
            subTicks++;
            if (subTicks == 20 || subTicks == 40) {
                screen.selectTabForTest("gear");
                screen.selectEntryForTest("cooking");
            }
            if (subTicks > 80 && "cooking".equals(selId)) {
                // Entry is focused; shoot the menu panel shot anyway (evidence over panel race).
                subTicks = 0;
                startCleanWait(client, Phase.MENU_SHOT);
                return;
            }
            if (subTicks > 110) {
                throw new IllegalStateException("/menu cooking panel did not load");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.MENU_SHOT);
    }

    private void tickMenuShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HubMenuScreen)) {
            throw new IllegalStateException("HubMenuScreen closed before screenshot");
        }
        HubMenuModel.PanelView view = HubClientMod.state().activePanelView();
        String detail = view != null && "cooking".equals(view.entryId())
                ? "entry=cooking title=" + view.title()
                : "entry=cooking view=pending";
        prepareCleanFrame(client);
        captureScreenshot(client, showcaseMode ? "10-menu-cooking-panel.png" : "01-menu-cooking-panel.png");
        recordPass("menu_cooking_panel", detail, now);

        HubMenuModel.PanelAction openAction = view == null ? null : findOpenTerminalAction(view);
        if (openAction != null) {
            HubNetworking.sendPanelAction("cooking", openAction.id(), "");
        } else {
            sendCommand(client, "cook");
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.COOK_OPEN_WAIT;
    }

    private void tickCookOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguCookingScreen screen)
                || !CookingClientState.get().hasSnapshot()) {
            subTicks++;
            if (subTicks == 25) {
                sendCommand(client, "cook");
            }
            if (subTicks > 70) {
                throw new IllegalStateException("FuguCookingScreen did not open via /cook");
            }
            return;
        }
        verifyCookingTabChrome(screen);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        classicItemsObserved = snap.classicDex().items().size();
        discoveredObserved = snap.classicDex().discoveredCount();
        if (classicItemsObserved < 1 && subTicks < 50) {
            // Wait for the populated classic dex page of the latest snapshot.
            subTicks++;
            return;
        }
        if (!CookingSnapshot.TAB_CLASSIC.equals(screen.activeTab())) {
            screen.selectTabForTest(CookingSnapshot.TAB_CLASSIC);
        }
        subTicks = 0;
        startCleanWait(client, Phase.CLASSIC_SHOT);
    }

    private void tickClassicShot(Minecraft client, long now) {
        FuguCookingScreen screen = requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        classicItemsObserved = snap.classicDex().items().size();
        discoveredObserved = snap.classicDex().discoveredCount();
        prepareCleanFrame(client);
        captureScreenshot(client, showcaseMode ? "08-ui-classic-40-dex.png" : "02-cook-classic-tab.png");
        recordPass(
                "cooking_classic_tab",
                "items=" + classicItemsObserved + " discovered=" + discoveredObserved,
                now);
        if (showcaseMode) {
            showcaseAiSent = false;
            switchToTab(client, screen, CookingSnapshot.TAB_AI, Phase.SHOWCASE_AI_WAIT);
        } else {
            switchToTab(client, screen, CookingSnapshot.TAB_AI, Phase.AI_WAIT);
        }
    }

    private void tickAiWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_AI.equals(screen.activeTab()) || !serverTabAcked(CookingSnapshot.TAB_AI)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_AI);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("AI tab did not open (no server ACK)");
            }
            return;
        }
        aiItemsObserved = CookingClientState.get().snapshot().aiDex().items().size();
        subTicks = 0;
        startCleanWait(client, Phase.AI_SHOT);
    }

    private void tickAiShot(Minecraft client, long now) {
        requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        aiItemsObserved = snap.aiDex().items().size();
        prepareCleanFrame(client);
        captureScreenshot(client, "03-cook-ai-tab.png");
        recordPass("cooking_ai_tab", "aiItems=" + aiItemsObserved, now);
        switchToTab(client, requireCookingScreen(client), CookingSnapshot.TAB_CONSULT, Phase.CONSULT_WAIT);
    }

    private void tickConsultWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_CONSULT.equals(screen.activeTab())
                || !serverTabAcked(CookingSnapshot.TAB_CONSULT)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_CONSULT);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Consult tab did not open (no server ACK)");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.CONSULT_SHOT);
    }

    private void tickConsultShot(Minecraft client, long now) {
        requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        int ingredients = snap.chefConsult().inventoryIngredients().size();
        prepareCleanFrame(client);
        captureScreenshot(client, "04-cook-consult-tab.png");
        recordPass("cooking_consult_tab", "ingredients=" + ingredients, now);
        switchToTab(client, requireCookingScreen(client), CookingSnapshot.TAB_STUDIO, Phase.STUDIO_WAIT);
    }

    private void tickStudioWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_STUDIO.equals(screen.activeTab())
                || !serverTabAcked(CookingSnapshot.TAB_STUDIO)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_STUDIO);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Studio tab did not open (no server ACK)");
            }
            return;
        }
        CookingSnapshot snap = CookingClientState.get().snapshot();
        customArtsObserved = snap.studio().myCustomArts().size();
        String firstKey =
                customArtsObserved > 0 ? snap.studio().myCustomArts().get(0).visualKey() : "";
        if (!firstKey.isBlank()) {
            // Nudge the 2D build so hasVisual reflects arrival, not just screen paint timing.
            CookingVisualGpuCache.get().resolve2dTexture(firstKey);
        }
        boolean firstCached =
                !firstKey.isBlank() && CookingVisualGpuCache.get().hasVisual(firstKey);
        if (customArtsObserved < 1 || !firstCached) {
            studioArtWaitTicks++;
            if (studioArtWaitTicks > 160) {
                throw new IllegalStateException(
                        "Studio custom art not cached: arts="
                                + customArtsObserved
                                + " firstKey="
                                + firstKey
                                + " cached="
                                + firstCached);
            }
            return;
        }
        studioArtWaitTicks = 0;
        subTicks = 0;
        startCleanWait(client, Phase.STUDIO_SHOT);
    }

    private void tickStudioShot(Minecraft client, long now) {
        FuguCookingScreen screen = requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        customArtsObserved = snap.studio().myCustomArts().size();
        prepareCleanFrame(client);
        captureScreenshot(client, "05-cook-studio-tab.png");
        recordPass("cooking_studio_tab", "customArts=" + customArtsObserved, now);
        screen.setPreviewAnglesForTest(95f, 30f);
        subTicks = 0;
        startCleanWait(client, Phase.STUDIO_ROTATED_SHOT);
    }

    private void tickStudioRotatedShot(Minecraft client, long now) {
        FuguCookingScreen screen = requireCookingScreen(client);
        prepareCleanFrame(client);
        captureScreenshot(client, "06-cook-studio-rotated.png");
        recordPass(
                "cooking_studio_rotated",
                "yaw=" + screen.previewYaw() + " pitch=" + screen.previewPitch(),
                now);
        switchToTab(client, screen, CookingSnapshot.TAB_SHOP, Phase.SHOP_WAIT);
    }

    private void tickShopWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        if (!CookingSnapshot.TAB_SHOP.equals(screen.activeTab())
                || !serverTabAcked(CookingSnapshot.TAB_SHOP)
                || snap.shop().items().size() < 1) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_SHOP);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("SHOP tab did not load items (no server ACK)");
            }
            return;
        }
        shopItemsObserved = snap.shop().items().size();
        subTicks = 0;
        startCleanWait(client, Phase.SHOP_SHOT);
    }

    private void tickShopShot(Minecraft client, long now) {
        requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        shopItemsObserved = snap.shop().items().size();
        prepareCleanFrame(client);
        captureScreenshot(client, showcaseMode ? "09-ui-cooking-shop.png" : "07-cook-shop-tab.png");
        recordPass("cooking_shop_tab", "shopItems=" + shopItemsObserved, now);
        if (showcaseMode) {
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 3;
            phase = Phase.CLEANUP;
            return;
        }
        switchToTab(client, requireCookingScreen(client), CookingSnapshot.TAB_SETTINGS, Phase.SETTINGS_WAIT);
    }

    private void tickSettingsWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_SETTINGS.equals(screen.activeTab())
                || !serverTabAcked(CookingSnapshot.TAB_SETTINGS)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_SETTINGS);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Settings tab did not open (no server ACK)");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.SETTINGS_SHOT);
    }

    private void tickSettingsShot(Minecraft client, long now) {
        requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        prepareCleanFrame(client);
        captureScreenshot(client, "08-cook-settings-tab.png");
        recordPass(
                "cooking_settings_tab",
                "feasts=" + snap.settings().feasts().size()
                        + " stations=" + snap.settings().stations().size()
                        + " minigame=" + snap.settings().minigameEnabled(),
                now);
        closeCurrentScreen(client);
        sendCommand(client, "cook classic");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLASSIC_CHEST_WAIT;
    }

    private void tickClassicChestWait(Minecraft client) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "cook classic");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("54-slot Paper /cook classic GUI did not open");
            }
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.CLASSIC_CHEST_SHOT);
    }

    private void tickClassicChestShot(Minecraft client, long now) {
        AbstractContainerScreen<?> chest = openChestWithTopSlots(client, 54);
        if (chest == null) {
            throw new IllegalStateException("54-slot /cook classic GUI closed before screenshot");
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "09-cook-classic-chest.png");
        recordPass(
                "cooking_classic_chest",
                "title="
                        + chest.getTitle().getString()
                        + " slots="
                        + (chest.getMenu().slots.size() - PLAYER_INV_SLOTS),
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.WORLD_POSE;
    }

    private void tickWorldPose(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        var player = client.player;
        if (player == null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        // Hold the seeded dish (carries fugu_cooking:visual_id) in the main hand.
        int slot = findSeededVisualSlot(player);
        if (slot < 0) {
            if (subTicks < 50) {
                subTicks++;
                tickWait = 2;
                return;
            }
            throw new IllegalStateException("Seeded dish item not found in bot inventory");
        }
        seededVisualKey = visualKeyOf(player.getInventory().getItem(slot));
        if (slot > 8) {
            int hotbar = moveToHotbar(client, player, slot, 0);
            if (hotbar < 0) {
                tickWait = 2;
                return;
            }
            slot = hotbar;
        }
        seededItemDisplayName = player.getInventory().getItem(slot).getHoverName().getString();
        player.getInventory().setSelectedSlot(slot);
        seededVisualCached =
                !seededVisualKey.isBlank()
                        && (CookingVisualGpuCache.get().hasVisual(seededVisualKey)
                                || CookingVisualGpuCache.get().resolve3dMesh(seededVisualKey) != null);
        if (!seededVisualCached) {
            // Holding the dish in first person makes the render mixins queue REQUEST_VISUAL;
            // wait for the VISUAL_DATA round-trip, but never pass without the cached visual.
            if (subTicks < 80) {
                subTicks++;
                tickWait = 2;
                return;
            }
            throw new IllegalStateException(
                    "Seeded visual not cached: key=" + seededVisualKey + " cached=false");
        }
        if (!worldStageBuilt) {
            // The server must have received SetCarriedItem before /data modify copies
            // SelectedItem into the three exposure entities, so settle a few ticks with
            // the slot already selected, then build the stage exactly once.
            worldStagePrepTicks++;
            if (worldStagePrepTicks < 4) {
                return;
            }
            buildWorldExposureStage(client);
            worldStageBuilt = true;
            return;
        }
        // Wait until all three exposure forms have spawned and synced to this client
        // within 10m, then let the shot settle for 10 ticks before capturing.
        updateWorldExposureCounts(client);
        if (worldFrameCount < 1 || worldDisplayCount < 1 || worldDropCount < 1) {
            worldEntityWaitTicks++;
            if (worldEntityWaitTicks > 60) {
                throw new IllegalStateException(
                        "World exposure entities did not all sync within 60 ticks: frame="
                                + worldFrameCount
                                + " display="
                                + worldDisplayCount
                                + " drop="
                                + worldDropCount);
            }
            return;
        }
        worldSettleTicks++;
        if (worldSettleTicks < 10) {
            return;
        }
        if (!worldSlotSwitchedForName) {
            // Cycle the hotbar selection away for one tick so that returning to the
            // seeded slot on the next tick retriggers the vanilla item-name highlight
            // (toolHighlightTimer) for the world shot instead of letting it fade out
            // during the long settle above.
            worldSlotSwitchedForName = true;
            player.getInventory().setSelectedSlot((slot + 1) % 9);
            tickWait = 1;
            return;
        }
        // The setSelectedSlot(slot) at the top of this method has just restored the
        // seeded slot on this tick, retriggering the name highlight. startCleanWait
        // itself waits CLEAN_FRAME_TICKS (6) ticks, so tickWait = 0 here captures
        // about 7-8 ticks after reselection: the arm has fully risen again while the
        // dish display name is still fully opaque.
        subTicks = 0;
        tickWait = 0;
        startCleanWait(client, Phase.WORLD_SHOT);
    }

    /**
     * Builds the world-exposure stage directly in front of the fixed camera ({@code tp
     * 10300.5 150 10299.5 yaw 0 pitch 12}, facing south): the same seeded custom-visual
     * hand item copied via {@code SelectedItem} into a glow item frame (left, on the
     * planks back wall), an item display on the centre slab, and a frozen dropped item on
     * the right slab — all four forms in one frame for 10-world-custom-visual.png.
     */
    private static void buildWorldExposureStage(Minecraft client) {
        sendCommand(client, "kill @e[tag=fugu_b240_world_test]");
        sendCommand(client, "fill 10299 150 10303 10299 151 10303 minecraft:oak_planks");
        sendCommand(client, "setblock 10300 150 10302 minecraft:oak_slab[type=bottom]");
        sendCommand(client, "setblock 10301 150 10302 minecraft:oak_slab[type=bottom]");
        sendCommand(
                client,
                "summon minecraft:glow_item_frame 10299 150 10302 {Facing:2b,Fixed:1b,Tags:[\"fugu_b240_world_test\"]}");
        sendCommand(
                client,
                "data modify entity @e[type=minecraft:glow_item_frame,tag=fugu_b240_world_test,limit=1] Item set from entity @s SelectedItem");
        sendCommand(
                client,
                "summon minecraft:item_display 10300.5 151.0 10302.5 {item:{id:\"minecraft:paper\",count:1},Tags:[\"fugu_b240_world_test\"]}");
        sendCommand(
                client,
                "data modify entity @e[type=minecraft:item_display,tag=fugu_b240_world_test,limit=1] item set from entity @s SelectedItem");
        sendCommand(
                client,
                "summon minecraft:item 10301.5 150.6 10302.5 {PickupDelay:32767s,Age:-32768s,Item:{id:\"minecraft:paper\",count:1},Tags:[\"fugu_b240_world_test\"]}");
        sendCommand(
                client,
                "data modify entity @e[type=minecraft:item,tag=fugu_b240_world_test,limit=1] Item set from entity @s SelectedItem");
        sendCommand(client, "tp @s 10300.5 150 10299.5 0 12");
    }

    /** Counts frame/display/drop entities synced within 10m of the player (stage area). */
    private void updateWorldExposureCounts(Minecraft client) {
        worldFrameCount = 0;
        worldDisplayCount = 0;
        worldDropCount = 0;
        if (client.level == null || client.player == null) {
            return;
        }
        var playerPos = client.player.position();
        for (var entity : client.level.entitiesForRendering()) {
            if (playerPos.distanceToSqr(entity.position()) > 100.0) {
                continue;
            }
            String type = entity.getType().toShortString();
            if ("glow_item_frame".equals(type)) {
                worldFrameCount++;
            } else if ("item_display".equals(type)) {
                worldDisplayCount++;
            } else if ("item".equals(type)) {
                worldDropCount++;
            }
        }
    }

    private void tickWorldShot(Minecraft client, long now) {
        if (seededVisualKey.isBlank() || !seededVisualCached) {
            throw new IllegalStateException(
                    "World shot requires cached seeded visual: key=" + seededVisualKey + " cached=" + seededVisualCached);
        }
        if (seededItemDisplayName == null
                || seededItemDisplayName.isEmpty()
                || "紙".equals(seededItemDisplayName)
                || "Paper".equals(seededItemDisplayName)
                || !seededItemDisplayName.contains("Botテスト料理")) {
            throw new IllegalStateException(
                    "World shot requires seeded dish display name: seededItemDisplayName="
                            + seededItemDisplayName);
        }
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during world dish shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "10-world-custom-visual.png");
        recordPass(
                "cooking_world_custom_visual",
                "visualKey="
                        + seededVisualKey
                        + " cached="
                        + seededVisualCached
                        + " frame="
                        + worldFrameCount
                        + " display="
                        + worldDisplayCount
                        + " drop="
                        + worldDropCount,
                now);
        subTicks = 0;
        tickWait = 3;
        phase = Phase.CLEANUP;
    }

    // ======================== B-247 showcase (showcaseMode only) ========================

    private void tickShowcaseVisualWait(Minecraft client) {
        showcaseVisualWaitTicks++;
        List<String> missing = new ArrayList<>();
        for (String key : SHOWCASE_VISUAL_KEYS) {
            Object mesh = CookingVisualGpuCache.get().resolve3dMesh(key);
            boolean cached = CookingVisualGpuCache.get().hasVisual(key) && mesh != null;
            if (!cached) {
                missing.add(key);
            }
        }
        if (missing.isEmpty()) {
            recordPass("showcase_visual_sync", "keys=" + SHOWCASE_VISUAL_KEYS, System.currentTimeMillis());
            showcaseStep = 0;
            showcasePlaceIndex = 0;
            showcasePlaceStage = 0;
            showcasePlaceWaitTicks = 0;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.SHOWCASE_KITCHEN_SETUP;
            return;
        }
        if (showcaseVisualWaitTicks % 15 == 0) {
            CookingNetworking.requestVisual(missing);
        }
        if (showcaseVisualWaitTicks > 200) {
            throw new IllegalStateException(
                    "Showcase visuals did not sync within 200 ticks: missing=" + missing);
        }
    }

    private List<ShowcasePlacement> showcasePlacements() {
        return List.of(
                new ShowcasePlacement(
                        "cook admin giveskillet " + user + " 1", new BlockPos(10298, 150, 10302), false),
                new ShowcasePlacement(
                        "cook admin giveutensil " + user + " cutting_board 1",
                        new BlockPos(10299, 150, 10302),
                        false),
                new ShowcasePlacement(
                        "cook admin giveutensil " + user + " stone_oven 1",
                        new BlockPos(10300, 150, 10302),
                        false),
                new ShowcasePlacement(
                        "cook admin giveutensil " + user + " cafe_counter 1",
                        new BlockPos(10301, 150, 10302),
                        false),
                new ShowcasePlacement(
                        "cook admin giveutensil " + user + " smoker_hearth 1",
                        new BlockPos(10302, 150, 10302),
                        false),
                new ShowcasePlacement(
                        "cook admin give " + user + " demon_king_feast 3 6",
                        new BlockPos(10301, 150, 10298),
                        true));
    }

    private static void buildShowcaseKitchen(Minecraft client) {
        sendCommand(client, "setblock 10297 150 10302 minecraft:campfire[lit=true]");
        sendCommand(client, "setblock 10297 151 10302 minecraft:water_cauldron[level=3]");
        sendCommand(client, "setblock 10298 150 10302 minecraft:campfire[lit=true]");
        sendCommand(client, "setblock 10299 150 10302 minecraft:stripped_oak_log");
        sendCommand(client, "setblock 10300 150 10302 minecraft:stone_bricks");
        sendCommand(client, "setblock 10301 150 10302 minecraft:polished_diorite");
        sendCommand(client, "setblock 10302 150 10302 minecraft:spruce_planks");
        sendCommand(client, "setblock 10300 150 10298 minecraft:oak_slab[type=bottom]");
        sendCommand(client, "setblock 10301 150 10298 minecraft:oak_planks");
        sendCommand(client, "setblock 10302 150 10298 minecraft:oak_slab[type=bottom]");
    }

    private static int findFirstNonEmptySlot(net.minecraft.client.player.LocalPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
            if (!inv.getItem(i).isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private static void useShowcasePlacement(
            Minecraft client, net.minecraft.client.player.LocalPlayer player, BlockPos support) {
        if (client.gameMode == null) {
            return;
        }
        BlockHitResult hit =
                new BlockHitResult(
                        Vec3.atCenterOf(support).add(0, 0.5, 0), Direction.UP, support, false);
        client.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
    }

    private void tickShowcaseKitchenSetup(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        var player = client.player;
        if (player == null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (showcaseStep == 0) {
            buildShowcaseKitchen(client);
            showcaseStep = 1;
            showcasePlaceIndex = 0;
            showcasePlaceStage = 0;
            showcasePlaceWaitTicks = 0;
            tickWait = 10;
            return;
        }
        List<ShowcasePlacement> placements = showcasePlacements();
        if (showcasePlaceIndex >= placements.size()) {
            if (showcasePlaceStage == 0) {
                sendCommand(client, "setblock 10299 150 10294 minecraft:oak_planks");
                sendCommand(client, "setblock 10299 151 10294 minecraft:oak_planks");
                sendCommand(client, "setblock 10299 152 10294 minecraft:oak_slab[type=bottom]");
                sendCommand(client, "clear @s");
                sendCommand(client, "tp @s 10299.2 152.5 10294.6 -5 24");
                showcasePlaceStage = 1;
                tickWait = 20;
                return;
            }
            setHudHidden(client, true);
            subTicks = 0;
            startCleanWait(client, Phase.SHOWCASE_KITCHEN_SHOT);
            return;
        }
        ShowcasePlacement placement = placements.get(showcasePlaceIndex);
        if (showcasePlaceStage == 0) {
            sendCommand(client, "clear @s");
            sendCommand(client, placement.command());
            showcasePlaceStage = 1;
            showcasePlaceWaitTicks = 0;
            tickWait = 6;
            return;
        }
        if (showcasePlaceStage == 1) {
            int slot = findFirstNonEmptySlot(player);
            if (slot < 0) {
                showcasePlaceWaitTicks++;
                if (showcasePlaceWaitTicks > 40) {
                    throw new IllegalStateException(
                            "Showcase placement item did not arrive: index=" + showcasePlaceIndex);
                }
                tickWait = 2;
                return;
            }
            int selected = slot;
            if (slot > 8) {
                selected = moveToHotbar(client, player, slot, 0);
            }
            player.getInventory().setSelectedSlot(selected);
            String tp =
                    String.format(
                            Locale.ROOT,
                            "tp @s %.1f 151 %.1f 0 16",
                            placement.support().getX() + 0.5,
                            placement.support().getZ() - 2 + 0.5);
            sendCommand(client, tp);
            showcasePlaceStage = 2;
            tickWait = 10;
            return;
        }
        if (showcasePlaceStage == 2) {
            if (placement.sneak()) {
                player.setShiftKeyDown(true);
                client.options.keyShift.setDown(true);
                showcasePlaceStage = 3;
                tickWait = 4;
                return;
            }
            useShowcasePlacement(client, player, placement.support());
            showcasePlaceStage = 4;
            tickWait = 10;
            return;
        }
        if (showcasePlaceStage == 3) {
            useShowcasePlacement(client, player, placement.support());
            showcasePlaceStage = 4;
            showcasePlaceWaitTicks = 0;
            tickWait = 10;
            return;
        }
        if (showcasePlaceStage == 4 && placement.sneak() && findFirstNonEmptySlot(player) >= 0) {
            if (showcasePlaceWaitTicks == 0) {
                showcasePlaceWaitTicks = 1;
                useShowcasePlacement(client, player, placement.support());
                tickWait = 10;
                return;
            }
            LOG.warn(
                    "Feast platter still in hand after sneak-place retry: index={}",
                    showcasePlaceIndex);
            throw new IllegalStateException("Feast platter did not place on table");
        }
        if (placement.sneak()) {
            player.setShiftKeyDown(false);
            client.options.keyShift.setDown(false);
        }
        showcasePlaceIndex++;
        showcasePlaceStage = 0;
        showcasePlaceWaitTicks = 0;
    }

    private void tickShowcaseKitchenShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during showcase kitchen shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "01-world-kitchen-6stations-feast.png");
        recordPass("showcase_kitchen_6stations_feast", "stations=6 feast=demon_king_feast", now);
        sendCommand(client, "cook admin clearstations");
        sendCommand(client, "cook admin clearfeasts");
        sendCommand(client, "cook admin clearskillets");
        sendCommand(client, "setblock 10297 151 10302 minecraft:air");
        for (int x = 10297; x <= 10302; x++) {
            sendCommand(client, "setblock " + x + " 150 10302 minecraft:air");
        }
        for (int x = 10300; x <= 10302; x++) {
            sendCommand(client, "setblock " + x + " 150 10298 minecraft:air");
        }
        for (int y = 150; y <= 152; y++) {
            sendCommand(client, "setblock 10299 " + y + " 10294 minecraft:air");
        }
        banquetDishIndex = 0;
        banquetStage = 0;
        subTicks = 0;
        tickWait = 10;
        phase = Phase.SHOWCASE_BANQUET_SETUP;
    }

    private void tickShowcaseBanquetSetup(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        var player = client.player;
        if (player == null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (banquetStage == 0) {
            sendCommand(client, "fill 10298 150 10302 10302 150 10302 minecraft:oak_slab[type=bottom]");
            sendCommand(client, "fill 10297 150 10303 10303 152 10303 minecraft:spruce_planks");
            sendCommand(client, "clear @s");
            banquetStage = 1;
            tickWait = 6;
            return;
        }
        if (banquetStage == 1) {
            for (ShowcaseDish dish : SHOWCASE_DISHES) {
                String cmd =
                        "give @s minecraft:cooked_beef[minecraft:custom_name={\"text\":\""
                                + dish.name()
                                + "\",\"color\":\"gold\",\"italic\":false},minecraft:custom_data={PublicBukkitValues:{\"fugu_cooking:visual_id\":\""
                                + dish.visualKey()
                                + "\"}}]";
                sendCommand(client, cmd);
            }
            banquetDishIndex = 0;
            banquetGiveWaitTicks = 0;
            banquetStage = 2;
            tickWait = 2;
            return;
        }
        if (banquetStage == 2) {
            // Wait until all five /give items have arrived in slots 0..4 with the
            // expected visual keys before copying the held item (max 80 ticks).
            List<String> missingGive = new ArrayList<>();
            for (int i = 0; i < SHOWCASE_DISHES.size(); i++) {
                ItemStack stack = player.getInventory().getItem(i);
                if (stack == null || stack.isEmpty()) {
                    missingGive.add(i + ":expected=" + SHOWCASE_DISHES.get(i).visualKey() + ",actual=");
                } else {
                    String actualKey = visualKeyOf(stack);
                    if (!SHOWCASE_DISHES.get(i).visualKey().equals(actualKey)) {
                        missingGive.add(i + ":expected=" + SHOWCASE_DISHES.get(i).visualKey() + ",actual=" + actualKey);
                    }
                }
            }
            if (!missingGive.isEmpty()) {
                banquetGiveWaitTicks++;
                if (banquetGiveWaitTicks > 80) {
                    throw new IllegalStateException(
                            "Showcase banquet /give items did not arrive within 80 ticks: missing="
                                    + missingGive);
                }
                return;
            }
            banquetGiveWaitTicks = 0;
            player.getInventory().setSelectedSlot(banquetDishIndex);
            banquetStage = 3;
            tickWait = 3;
            return;
        }
        if (banquetStage == 3) {
            double x = 10298.5 + banquetDishIndex;
            int xBlock = 10298 + banquetDishIndex;
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "summon item_display %.3f 151.075 10302.5 {item:{id:\"cooked_beef\",count:1},Tags:[\"fugu_b247_showcase\",\"fugu_b247_disp_%d\"]}",
                            x, banquetDishIndex));
            sendCommand(
                    client,
                    "data merge entity @e[type=item_display,tag=fugu_b247_disp_"
                            + banquetDishIndex
                            + ",limit=1] {transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],translation:[0f,0f,0f],scale:[1.15f,1.15f,1.15f]}}");
            sendCommand(client, CookingShowcaseHelper.copySelectedToDisplayCmd(banquetDishIndex));
            sendCommand(
                    client,
                    String.format(
                            Locale.ROOT,
                            "summon minecraft:glow_item_frame %d 151 10302 {Facing:2b,Fixed:1b,Tags:[\"fugu_b247_showcase\",\"fugu_b247_frame_%d\"]}",
                            xBlock, banquetDishIndex));
            sendCommand(client, CookingShowcaseHelper.copySelectedToFrameCmd(banquetDishIndex));
            banquetDishIndex++;
            banquetStage = banquetDishIndex >= SHOWCASE_DISHES.size() ? 4 : 2;
            tickWait = 2;
            return;
        }
        if (banquetStage == 4) {
            setHudHidden(client, true);
            sendCommand(client, "fill 10293 150 10303 10307 153 10303 minecraft:spruce_planks");
            player.getInventory().setSelectedSlot(8);
            sendCommand(client, "setblock 10300 150 10298 minecraft:oak_slab[type=bottom]");
            sendCommand(client, "tp @s 10300.5 150.5 10298.8 0 12");
            banquetStage = 5;
            tickWait = 20;
            return;
        }
        subTicks = 0;
        startCleanWait(client, Phase.SHOWCASE_BANQUET_SHOT);
    }

    private void tickShowcaseBanquetShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during showcase banquet shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "02-world-ai-prototypes-banquet.png");
        recordPass("showcase_ai_prototypes_banquet", "dishes=" + SHOWCASE_DISHES.size(), now);
        closeupStage = 0;
        subTicks = 0;
        tickWait = 3;
        phase = Phase.SHOWCASE_CLOSEUP_SETUP;
    }

    private void tickShowcaseCloseupSetup(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        var player = client.player;
        if (player == null) {
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (closeupStage == 0) {
            setHudHidden(client, false);
            sendCommand(client, "setblock 10301 150 10301 minecraft:oak_slab[type=bottom]");
            player.getInventory().setSelectedSlot(1);
            closeupStage = 1;
            tickWait = 3;
            return;
        }
        if (closeupStage == 1) {
            sendCommand(
                    client,
                    "summon minecraft:item 10301.5 150.65 10301.5 {PickupDelay:32767s,Age:-32768s,Item:{id:\"minecraft:cooked_beef\",count:1},Tags:[\"fugu_b247_showcase\",\"fugu_b247_drop\"]}");
            sendCommand(client, CookingShowcaseHelper.copySelectedToDropCmd());
            player.getInventory().setSelectedSlot(0);
            closeupStage = 2;
            tickWait = 3;
            return;
        }
        if (closeupStage == 2) {
            sendCommand(client, "tp @s 10300.0 150.0 10299.6 4 14");
            closeupStage = 3;
            tickWait = 20;
            return;
        }
        if (closeupStage == 3) {
            player.getInventory().setSelectedSlot(1);
            closeupStage = 4;
            tickWait = 1;
            return;
        }
        player.getInventory().setSelectedSlot(0);
        subTicks = 0;
        startCleanWait(client, Phase.SHOWCASE_CLOSEUP_SHOT);
    }

    private void tickShowcaseCloseupShot(Minecraft client, long now) {
        if (client.player == null) {
            throw new IllegalStateException("No player during showcase closeup shot");
        }
        String heldKey = visualKeyOf(client.player.getMainHandItem());
        if (!"ai:b247_ramen".equals(heldKey)) {
            throw new IllegalStateException(
                    "Showcase closeup requires ai:b247_ramen in main hand: heldKey=" + heldKey);
        }
        if (client.gui.screen() != null) {
            throw new IllegalStateException(
                    "Unexpected screen open during showcase closeup shot: "
                            + client.gui.screen().getClass().getSimpleName());
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "03-world-ai-prototype-closeup-hand.png");
        recordPass("showcase_ai_prototype_closeup_hand", "visualKey=" + heldKey, now);
        subTicks = 0;
        tickWait = 2;
        phase = Phase.PREP_SETTLE_WAIT;
    }

    private void tickShowcaseAiWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_AI.equals(screen.activeTab()) || !serverTabAcked(CookingSnapshot.TAB_AI)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_AI);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Showcase AI tab did not open (no server ACK)");
            }
            return;
        }
        CookingSnapshot snap = CookingClientState.get().snapshot();
        if (!showcaseAiSent) {
            CookingNetworking.aiDexPage(0, "ai:b247_ramen", snap.generation());
            showcaseAiSent = true;
            subTicks = 0;
            return;
        }
        if (!(snap.aiDex().selectedComboHash().contains("b247_ramen")
                && snap.selectedAiItem() != null
                && snap.selectedAiItem().comboHash().contains("b247_ramen"))) {
            subTicks++;
            if (subTicks == 40) {
                CookingNetworking.aiDexPage(
                        0, "ai:b247_ramen", CookingClientState.get().snapshot().generation());
            }
            if (subTicks > 90) {
                throw new IllegalStateException(
                        "Showcase AI dex b247_ramen not selected: selected="
                                + snap.aiDex().selectedComboHash()
                                + " selectedAiItem="
                                + (snap.selectedAiItem() == null
                                        ? "null"
                                        : snap.selectedAiItem().comboHash()));
            }
            return;
        }
        aiItemsObserved = snap.aiDex().items().size();
        screen.setPreviewAnglesForTest(-32f, 22f);
        subTicks = 0;
        startCleanWait(client, Phase.SHOWCASE_AI_SHOT);
    }

    private void tickShowcaseAiShot(Minecraft client, long now) {
        requireCookingScreen(client);
        CookingSnapshot snap = CookingClientState.get().snapshot();
        aiItemsObserved = snap.aiDex().items().size();
        prepareCleanFrame(client);
        captureScreenshot(client, "05-ui-ai-dex-prototypes.png");
        recordPass(
                "cooking_ai_tab_showcase",
                "aiItems=" + aiItemsObserved + " selected=b247_ramen yaw=-32 pitch=22",
                now);
        rotIndex = 0;
        rotStage = 0;
        subTicks = 0;
        tickWait = 0;
        phase = Phase.SHOWCASE_ROTATE;
    }

    private void tickShowcaseRotate(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (rotStage == 0) {
            try {
                Files.createDirectories(resolveOutDir(client).resolve("frames"));
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to create showcase frames directory", ex);
            }
            float yaw = -32f + rotIndex * 10f;
            screen.setPreviewAnglesForTest(yaw, 22f);
            rotStage = 1;
            tickWait = 2;
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, String.format(Locale.ROOT, "frames/rot_%02d.png", rotIndex));
        rotIndex++;
        rotStage = 0;
        if (rotIndex >= 36) {
            rotIndex = 0;
            showcaseParfaitSent = false;
            subTicks = 0;
            tickWait = 2;
            phase = Phase.SHOWCASE_PARFAIT_WAIT;
        }
    }

    private void tickShowcaseParfaitWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_AI.equals(screen.activeTab()) || !serverTabAcked(CookingSnapshot.TAB_AI)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_AI);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Showcase parfait AI tab did not stay open");
            }
            return;
        }
        CookingSnapshot snap = CookingClientState.get().snapshot();
        if (!showcaseParfaitSent) {
            CookingNetworking.aiDexPage(0, "ai:b247_parfait", snap.generation());
            showcaseParfaitSent = true;
            subTicks = 0;
            return;
        }
        if (!(snap.aiDex().selectedComboHash().contains("b247_parfait")
                && snap.selectedAiItem() != null
                && snap.selectedAiItem().comboHash().contains("b247_parfait"))) {
            subTicks++;
            if (subTicks == 40) {
                CookingNetworking.aiDexPage(
                        0, "ai:b247_parfait", CookingClientState.get().snapshot().generation());
            }
            if (subTicks > 90) {
                throw new IllegalStateException(
                        "Showcase AI dex b247_parfait not selected: selected="
                                + snap.aiDex().selectedComboHash()
                                + " selectedAiItem="
                                + (snap.selectedAiItem() == null
                                        ? "null"
                                        : snap.selectedAiItem().comboHash()));
            }
            return;
        }
        aiItemsObserved = snap.aiDex().items().size();
        screen.setPreviewAnglesForTest(48f, 24f);
        subTicks = 0;
        startCleanWait(client, Phase.SHOWCASE_PARFAIT_SHOT);
    }

    private void tickShowcaseParfaitShot(Minecraft client, long now) {
        FuguCookingScreen screen = requireCookingScreen(client);
        prepareCleanFrame(client);
        captureScreenshot(client, "06-ui-ai-dex-parfait-rotated.png");
        recordPass("cooking_ai_parfait_showcase", "selected=b247_parfait yaw=48 pitch=24", now);
        showcaseStudioSent = false;
        switchToTab(client, screen, CookingSnapshot.TAB_STUDIO, Phase.SHOWCASE_STUDIO_WAIT);
    }

    private void tickShowcaseStudioWait(Minecraft client) {
        FuguCookingScreen screen = requireCookingScreen(client);
        if (!CookingSnapshot.TAB_STUDIO.equals(screen.activeTab())
                || !serverTabAcked(CookingSnapshot.TAB_STUDIO)) {
            subTicks++;
            if (subTicks == 15) {
                screen.selectTabForTest(CookingSnapshot.TAB_STUDIO);
            }
            if (subTicks > 50) {
                throw new IllegalStateException("Showcase studio tab did not open (no server ACK)");
            }
            return;
        }
        CookingSnapshot snap = CookingClientState.get().snapshot();
        if (!showcaseStudioSent) {
            CookingNetworking.studioSelect("ai:b247_hamburg", "ai:b247_hamburg", snap.generation());
            showcaseStudioSent = true;
            subTicks = 0;
            return;
        }
        boolean selected =
                snap.studio().targetVisualKey().contains("b247_hamburg")
                        || snap.studio().targetComboHash().contains("b247_hamburg");
        if (!selected) {
            subTicks++;
            if (subTicks == 40) {
                CookingNetworking.studioSelect(
                        "ai:b247_hamburg",
                        "ai:b247_hamburg",
                        CookingClientState.get().snapshot().generation());
            }
            if (subTicks > 90) {
                throw new IllegalStateException(
                        "Showcase studio b247_hamburg not selected: targetVisualKey="
                                + snap.studio().targetVisualKey()
                                + " targetComboHash="
                                + snap.studio().targetComboHash());
            }
            return;
        }
        screen.setPreviewAnglesForTest(-28f, 24f);
        subTicks = 0;
        startCleanWait(client, Phase.SHOWCASE_STUDIO_SHOT);
    }

    private void tickShowcaseStudioShot(Minecraft client, long now) {
        FuguCookingScreen screen = requireCookingScreen(client);
        prepareCleanFrame(client);
        captureScreenshot(client, "07-ui-studio-vessels.png");
        recordPass("cooking_studio_showcase", "selected=b247_hamburg yaw=-28 pitch=24", now);
        switchToTab(client, screen, CookingSnapshot.TAB_SHOP, Phase.SHOP_WAIT);
    }

    private void startCleanWait(Minecraft client, Phase nextShotPhase) {
        prepareCleanFrame(client);
        cleanTicks = CLEAN_FRAME_TICKS;
        afterCleanPhase = nextShotPhase;
        phase = Phase.CLEAN_FRAME_WAIT;
    }

    private void tickCleanFrameWait(Minecraft client) {
        prepareCleanFrame(client);
        if (cleanTicks > 0) {
            cleanTicks--;
            return;
        }
        phase = afterCleanPhase;
    }

    // MC 26.2: Options.hideGui no longer exists; F1 state lives in Hud (isHidden/toggle).
    private static void setHudHidden(Minecraft client, boolean hidden) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.isHidden() != hidden) {
            client.gui.hud.toggle();
        }
    }

    private void tickCleanup(Minecraft client) {
        setHudHidden(client, false);
        client.options.setCameraType(CameraType.FIRST_PERSON);
        closeCurrentScreen(client);
        if (client.gui.screen() != null) {
            client.gui.setScreen(null);
        }
        if (showcaseMode) {
            client.options.keyShift.setDown(false);
            if (client.player != null) {
                client.player.setShiftKeyDown(false);
            }
            cleanupShowcaseStage(client);
            try {
                sendCommand(client, "clear @s");
            } catch (Throwable ignored) {
            }
            tickWait = 8;
            phase = Phase.FINISH;
            return;
        }
        String artKeyToDelete = seededVisualKey.isBlank() ? fallbackSeededVisualKey(client) : seededVisualKey;
        if (!artKeyToDelete.isBlank()) {
            try {
                sendCommand(client, "cook art delete " + artKeyToDelete);
            } catch (Throwable ignored) {
            }
        }
        cleanupCookingStage(client);
        try {
            sendCommand(client, "clear @s");
        } catch (Throwable ignored) {
        }
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                showcaseMode
                        ? "closed screens, removed showcase entities/stations/feasts/skillets, cleared stage/inventory"
                        : "closed screens, deleted seeded art, restored arena cleanly",
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    /** Strict server ACK: the latest SNAPSHOT's tab must equal the expected tab. */
    private static boolean serverTabAcked(String expectedTab) {
        CookingSnapshot snap = CookingClientState.get().snapshot();
        return snap != null && expectedTab.equals(snap.tab());
    }

    private void switchToTab(Minecraft client, FuguCookingScreen screen, String tab, Phase waitPhase) {
        screen.selectTabForTest(tab);
        subTicks = 0;
        tickWait = 2;
        phase = waitPhase;
    }

    // ======================== Stage & item helpers ========================

    private static boolean isStageAreaLoaded(Minecraft client) {
        if (client.level == null || client.player == null) {
            return false;
        }
        var pos = client.player.blockPosition();
        if (Math.abs(pos.getX() - 10300) > 8 || Math.abs(pos.getZ() - 10299) > 8) {
            return false;
        }
        // The /fill stage spans 10290..10310 on both axes (4 chunks: 643..644); checking only
        // the centre would let buildCookingStage silently no-op into unloaded corner chunks.
        int[][] corners = {
            {10290, 10290},
            {10290, 10310},
            {10310, 10290},
            {10310, 10310}
        };
        for (int[] corner : corners) {
            if (!client.level.isLoaded(new net.minecraft.core.BlockPos(corner[0], 149, corner[1]))) {
                return false;
            }
        }
        return true;
    }

    private static void buildCookingStage(Minecraft client) {
        sendCommand(client, "time set 4500");
        sendCommand(client, "weather clear");
        sendCommand(client, "fill 10290 148 10290 10310 148 10310 minecraft:stone");
        sendCommand(client, "fill 10295 149 10295 10305 149 10305 minecraft:oak_planks");
        sendCommand(client, "setblock 10297 150 10297 minecraft:lantern");
        sendCommand(client, "setblock 10303 150 10297 minecraft:lantern");
        sendCommand(client, "setblock 10297 150 10303 minecraft:lantern");
        sendCommand(client, "setblock 10303 150 10303 minecraft:lantern");
    }

    private static void cleanupCookingStage(Minecraft client) {
        // Remove the world-exposure entities first so none survive the scenario, then
        // remove the ENTIRE stage volume (y=148..152 incl. the y=149 floor) back to air.
        sendCommand(client, "kill @e[tag=fugu_b240_world_test]");
        sendCommand(client, "fill 10290 148 10290 10310 152 10310 minecraft:air");
    }

    private static void buildShowcaseCookingStage(Minecraft client) {
        sendCommand(client, "time set 4500");
        sendCommand(client, "weather clear");
        sendCommand(client, "fill 10290 148 10290 10310 148 10310 minecraft:stone");
        sendCommand(client, "fill 10291 149 10291 10309 149 10309 minecraft:oak_planks");
        sendCommand(client, "fill 10291 150 10304 10309 154 10304 minecraft:spruce_planks");
        sendCommand(client, "fill 10291 150 10291 10291 154 10304 minecraft:spruce_planks");
        sendCommand(client, "fill 10309 150 10291 10309 154 10304 minecraft:spruce_planks");
        sendCommand(client, "fill 10295 150 10304 10295 154 10304 minecraft:stripped_oak_log");
        sendCommand(client, "fill 10305 150 10304 10305 154 10304 minecraft:stripped_oak_log");
        sendCommand(client, "fill 10292 153 10303 10308 153 10303 minecraft:oak_slab[type=top]");
        sendCommand(client, "setblock 10295 152 10303 minecraft:lantern[hanging=true]");
        sendCommand(client, "setblock 10298 152 10303 minecraft:lantern[hanging=true]");
        sendCommand(client, "setblock 10301 152 10303 minecraft:lantern[hanging=true]");
        sendCommand(client, "setblock 10304 152 10303 minecraft:lantern[hanging=true]");
        sendCommand(client, "setblock 10293 150 10297 minecraft:lantern");
        sendCommand(client, "setblock 10307 150 10297 minecraft:lantern");
    }

    private static void cleanupShowcaseStage(Minecraft client) {
        sendCommand(client, "kill @e[tag=fugu_b247_showcase]");
        sendCommand(client, "cook admin clearstations");
        sendCommand(client, "cook admin clearfeasts");
        sendCommand(client, "cook admin clearskillets");
        sendCommand(client, "fill 10290 148 10290 10310 156 10310 minecraft:air");
    }

    /** Seeded art key from the latest snapshot's custom arts, when the field was never set. */
    private static String fallbackSeededVisualKey() {
        try {
            CookingSnapshot snap = CookingClientState.get().snapshot();
            if (snap != null && !snap.studio().myCustomArts().isEmpty()) {
                return snap.studio().myCustomArts().get(0).visualKey();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /**
     * Seeded art key for cleanup when {@code seededVisualKey} was never captured (early failure
     * after {@code seedSent} but before the first snapshot / world-pose step): prefer the
     * {@code visual_id} already sitting in the player's inventory / main hand, and only fall
     * back to the snapshot's custom-art list when the inventory carries no seeded dish.
     */
    private static String fallbackSeededVisualKey(Minecraft client) {
        try {
            if (client != null && client.player != null) {
                String heldKey = visualKeyOf(client.player.getMainHandItem());
                if (!heldKey.isBlank()) {
                    return heldKey;
                }
                Inventory inv = client.player.getInventory();
                for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
                    String key = visualKeyOf(inv.getItem(i));
                    if (!key.isBlank()) {
                        return key;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallbackSeededVisualKey();
    }

    private static String visualKeyOf(ItemStack stack) {
        // Canonical resolver returns null for ordinary items; normalize to "" for callers.
        String key = CookingVisualGpuCache.resolveVisualKey(stack);
        return key == null ? "" : key;
    }

    private static int findSeededVisualSlot(net.minecraft.client.player.LocalPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < PLAYER_INV_SLOTS; i++) {
            if (!visualKeyOf(inv.getItem(i)).isBlank()) {
                return i;
            }
        }
        return -1;
    }

    private static int moveToHotbar(
            Minecraft client, net.minecraft.client.player.LocalPlayer player, int invSlot, int preferredHotbar) {
        if (invSlot >= 0 && invSlot <= 8) {
            return invSlot;
        }
        client.gameMode.handleContainerInput(
                player.inventoryMenu.containerId,
                invSlot,
                preferredHotbar,
                ContainerInput.SWAP,
                player);
        return preferredHotbar;
    }

    private static HubMenuModel.PanelAction findOpenTerminalAction(HubMenuModel.PanelView view) {
        if (view == null) {
            return null;
        }
        for (HubMenuModel.PanelAction a : view.actions()) {
            if (a.enabled() && a.label().contains("専用UI")) {
                return a;
            }
        }
        for (HubMenuModel.PanelAction a : view.actions()) {
            if (a.enabled() && "primary".equals(a.style())) {
                return a;
            }
        }
        return null;
    }

    private FuguCookingScreen requireCookingScreen(Minecraft client) {
        if (client.gui.screen() instanceof FuguCookingScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguCookingScreen at phase="
                        + phase
                        + ", actual="
                        + (client.gui.screen() == null
                                ? "null"
                                : client.gui.screen().getClass().getSimpleName()));
    }

    private static void verifyCookingTabChrome(FuguCookingScreen screen) {
        boolean[] found = new boolean[CookingLayoutMath.TAB_COUNT];
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn) {
                String label = btn.getMessage().getString().trim();
                for (int i = 0; i < CookingLayoutMath.TAB_COUNT; i++) {
                    if (label.equals(CookingLayoutMath.tabLabel(i))) {
                        found[i] = true;
                    }
                }
            }
        }
        for (int i = 0; i < found.length; i++) {
            if (!found[i]) {
                throw new IllegalStateException("Missing expected cooking tab button: " + CookingLayoutMath.tabLabel(i));
            }
        }
    }

    private static void prepareCleanFrame(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
        CompanionHudState.get().setClientUpdateNotice("");
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        if (client != null && client.gui != null && client.gui.screen() != null) {
            parkCursorTopLeft(client);
        }
    }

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
                double guiX = 4.0 * window.getGuiScaledWidth() / Math.max(1.0, window.getScreenWidth());
                double guiY = 4.0 * window.getGuiScaledHeight() / Math.max(1.0, window.getScreenHeight());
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

    private static AbstractContainerScreen<?> openChestWithTopSlots(
            Minecraft client, int expectedTopSlots) {
        Screen active = client.gui.screen();
        if (!(active instanceof AbstractContainerScreen<?> chest)) {
            return null;
        }
        int topSlots = chest.getMenu().slots.size() - PLAYER_INV_SLOTS;
        return topSlots == expectedTopSlots ? chest : null;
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
        setHudHidden(client, false);
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot cooking-ui failed at phase={}: {}", phase, msg, t);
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
            if (client.options != null) {
                client.options.setCameraType(CameraType.FIRST_PERSON);
            }
            if (!client.getConnection().getConnection().isConnected()) {
                return;
            }
            closeCurrentScreen(client);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
            if (showcaseMode) {
                if (client.options != null) {
                    client.options.keyShift.setDown(false);
                }
                if (client.player != null) {
                    client.player.setShiftKeyDown(false);
                }
                cleanupShowcaseStage(client);
                try {
                    sendCommand(client, "clear @s");
                } catch (Throwable ignored) {
                }
                return;
            }
            String artKeyToDelete =
                    seededVisualKey.isBlank() ? fallbackSeededVisualKey(client) : seededVisualKey;
            if (!artKeyToDelete.isBlank()) {
                try {
                    sendCommand(client, "cook art delete " + artKeyToDelete);
                } catch (Throwable ignored) {
                }
            }
            try {
                sendCommand(client, "kill @e[tag=fugu_b240_world_test]");
            } catch (Throwable ignored) {
            }
            cleanupCookingStage(client);
            try {
                sendCommand(client, "clear @s");
            } catch (Throwable ignored) {
            }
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
        sb.append("    \"classicItemsObserved\": ").append(classicItemsObserved).append(",\n");
        sb.append("    \"discoveredObserved\": ").append(discoveredObserved).append(",\n");
        sb.append("    \"aiItemsObserved\": ").append(aiItemsObserved).append(",\n");
        sb.append("    \"shopItemsObserved\": ").append(shopItemsObserved).append(",\n");
        sb.append("    \"customArtsObserved\": ").append(customArtsObserved).append(",\n");
        sb.append("    \"seededVisualKey\": \"").append(escapeJson(seededVisualKey)).append("\",\n");
        sb.append("    \"seededVisualCached\": ").append(seededVisualCached).append(",\n");
        sb.append("    \"seededItemDisplayName\": \"").append(escapeJson(seededItemDisplayName)).append("\",\n");
        sb.append("    \"packAccepted\": ").append(packAccepted).append(",\n");
        sb.append("    \"packLoaded\": ").append(packLoaded).append(",\n");
        sb.append("    \"worldFrameCount\": ").append(worldFrameCount).append(",\n");
        sb.append("    \"worldDisplayCount\": ").append(worldDisplayCount).append(",\n");
        sb.append("    \"worldDropCount\": ").append(worldDropCount).append("\n");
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

    /**
     * True only when the integrated cooking pack is actually applied: its cafe-counter item
     * model is present in the resource manager and no loading overlay is active. Mirrors
     * AlchemyUiBotScenario.isPotionResourcePackLoaded.
     */
    private static boolean isCookingResourcePackLoaded(Minecraft client) {
        if (client == null || client.getResourceManager() == null || client.gui == null) {
            return false;
        }
        return client.gui.overlay() == null
                && client
                        .getResourceManager()
                        .getResource(
                                Identifier.fromNamespaceAndPath(
                                        "fugu_cooking", "items/cafe_counter.json"))
                        .isPresent();
    }

    /**
     * Accepts (never declines) the server resource-pack prompt: prefer yes/proceed/accept/
     * 承諾/同意 buttons, avoid いいえ/拒否/no/decline/cancel, and record {@code packAccepted}.
     * Declining here was the root cause of every purple-black checker texture in the audit.
     */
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
            LOG.info(
                    "Accepting PackConfirmScreen resource pack via button: {}",
                    chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            packAccepted = true;
            tickWait = Math.max(tickWait, 40);
            return true;
        }
        return false;
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
